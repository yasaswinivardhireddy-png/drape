# Drape

[![CI](https://github.com/yasaswinivardhireddy-png/drape/actions/workflows/ci.yml/badge.svg)](https://github.com/yasaswinivardhireddy-png/drape/actions/workflows/ci.yml)

**Backend for a fashion e-commerce store: catalog search and flash-sale checkout.** Java 21 / Spring Boot 3 API,
Go indexer, PostgreSQL, Redis, Kafka and Elasticsearch.

A fashion store breaks in predictable places: a flash sale oversells the last 100 units, a double-clicked "Pay" button
creates two orders, a hot product page melts the database the moment its cache entry expires, the search index
shows yesterday's price because an old event arrived after a new one. Drape is built around those failure modes, and
CI proves each one on a 100,000-style catalog: thousands of concurrent buyers against 100 units, a search load
test, and an indexer that is SIGKILLed in the middle of a write storm.

## What it does

| Area | Behavior |
|---|---|
| **Catalog** | Styles (brand, category, MRP, selling price, attributes) with one SKU per colour × size. PostgreSQL (Flyway) is the source of truth. Every write bumps the style's `version` and inserts a full snapshot event into a **transactional outbox** in the same transaction; a relay (one at a time, PostgreSQL advisory lock) publishes them in id order to Kafka `catalog.changes`, keyed by style id, so each style's events stay ordered on one partition. |
| **Search** | `GET /v1/search`: Elasticsearch multi-match with fuzziness (`jeens` → jeans, `florl dres` → floral dress), filters on brand, category, price range and minimum discount, **size / colour filters on in-stock SKUs only** (nested query), facet counts via aggregations, sorts by relevance, price, discount, newest and popularity, and deep pagination with an opaque `search_after` cursor. |
| **Indexer (Go)** | Consumes `catalog.changes`, dedupes each batch to the newest version per style and bulk-indexes with **`version_type=external`**, so a duplicate or out-of-order event can never overwrite a newer document (deletes are versioned tombstones). Transient failures retry with exponential backoff and jitter; poison messages and permanently rejected documents go to `catalog.changes.dlq` with the reason in headers. Offsets are committed only after a batch is in Elasticsearch; graceful shutdown on SIGTERM; Prometheus metrics on `:9100/metrics`. |
| **Product page** | `GET /v1/styles/{id}`: Redis cache-aside with a jittered TTL (10 min ± 10%) so entries loaded together do not expire together. **Stampede protection** at two levels: in-process single-flight, then a Redis lock (`SET NX PX`) so only one instance loads from PostgreSQL while the others wait for the value. A Kafka consumer invalidates the entry on every catalog change and remembers the newest version, so a slow loader cannot put a stale page back. |
| **Pricing** | `POST /v1/cart/price`: composable discount rules (strategy) run through a chain in stage order: style discount → bundle (buy 2 get 1) → coupon (minimum cart value, cap) → bank offer (cap). The engine evaluates every valid combination (exclusivity groups) and picks the lowest payable amount, then the fewest rules, then rule ids, so the result is deterministic. Money is integer paise throughout. |
| **Flash-sale checkout** | `POST /v1/checkout` with an `Idempotency-Key`. One **Redis Lua script reserves every SKU of the cart or none** (no oversell, no partial holds). The hold expires after a TTL and a sweeper releases it. Orders follow an explicit state machine persisted in PostgreSQL; payment goes through a `PaymentGateway` interface (a simulator with declines and latency). Replays with the same key return the same order (`Idempotent-Replayed: true`), the same key with a different cart is a 422, concurrent duplicates create one order. |
| **Reconciliation** | A scheduled job (and `GET /v1/admin/reconcile`) checks, per SKU, that units left in Redis + units held + units sold in PostgreSQL == units loaded for the sale. |
| **Rate limiting** | Per-user token bucket in Redis (Lua) on checkout: 10-request burst, 1 request/s refill, `429 rate_limited`. |
| **Operations** | Actuator health and Prometheus metrics (`drape.checkout`, `drape.pdp.cache`, `drape.outbox.published`, `drape.reservations.expired`, `drape.reconcile.ok`, …), RFC 9457 problem details, virtual threads. |

## Architecture

```mermaid
flowchart LR
    client([shoppers / admin]) -->|REST| api

    subgraph api[drape-api · Java 21 · Spring Boot 3]
        catalog[Catalog service]
        search[Search API]
        pdp[Product page<br/>cache-aside + single-flight]
        checkout[Checkout<br/>order state machine]
        pricing[Pricing engine]
        relay[Outbox relay<br/>advisory lock]
        sweeper[Reservation sweeper<br/>+ reconciler]
    end

    catalog -->|style + outbox row<br/>same transaction| pg[(PostgreSQL<br/>source of truth)]
    checkout -->|orders| pg
    relay -->|poll outbox| pg
    relay -->|catalog.changes<br/>key = style id| kafka[[Kafka KRaft]]
    kafka -->|invalidate| pdp
    kafka --> indexer[drape-indexer · Go<br/>bulk + external versions]
    indexer -->|poison| dlq[[catalog.changes.dlq]]
    indexer -->|_bulk| es[(Elasticsearch)]
    search --> es
    pdp <-->|cache, lock| redis[(Redis)]
    pdp -->|miss| pg
    checkout -->|Lua: reserve all-or-none,<br/>token bucket| redis
    checkout --> pricing
    sweeper --> redis
    sweeper --> pg
```

## Low-level design

### Pricing: strategy + chain, best combination

```mermaid
classDiagram
    direction LR
    class PricingRule {
        <<interface>>
        +id() String
        +stage() Stage
        +exclusivityGroup() String
        +mandatory() boolean
        +isCandidate(PricingRequest) boolean
        +evaluate(PricingRequest, PricingState) Optional~Adjustment~
    }
    class Stage {
        <<enum>>
        STYLE
        BUNDLE
        COUPON
        PAYMENT
    }
    class PricingEngine {
        -List~PricingRule~ mandatory
        -List~PricingRule~ optional
        +price(PricingRequest) PriceBreakdown
    }
    class PricingChain {
        +run(PricingRequest) Optional~PricingState~
    }
    class PricingState {
        +mrpTotal() Money
        +payable() Money
        +apply(Adjustment) PricingState
    }
    class Money {
        <<record>>
        long paise
    }
    PricingRule <|.. StyleDiscountRule
    PricingRule <|.. BuyXGetYFreeRule
    PricingRule <|.. CouponRule
    PricingRule <|.. BankOfferRule
    PricingRule --> Stage
    PricingEngine --> PricingChain : one per valid subset
    PricingChain --> PricingRule : stage order
    PricingChain --> PricingState : immutable
    PricingEngine --> PriceBreakdown
    PricingState --> Money
```

`PricingEngine` runs a `PricingChain` for every subset of the candidate optional rules that respects exclusivity
groups (at most 2^12 short chains). A chain is invalid if an optional rule no longer applies at its turn, e.g. a
coupon whose minimum cart value is not met after the bundle discount. Winner: lowest payable, then fewest rules,
then rule ids, independent of registration order.

### Order state machine

```mermaid
stateDiagram-v2
    [*] --> CREATED : idempotency key claimed
    CREATED --> RESERVED : Lua reserve (all SKUs or none)
    CREATED --> CANCELLED : out of stock
    CREATED --> EXPIRED : stuck > 2 × hold TTL (sweeper)
    RESERVED --> PAID : payment captured
    RESERVED --> CANCELLED : payment declined (stock released)
    RESERVED --> EXPIRED : hold TTL passed (sweeper releases stock)
    PAID --> CONFIRMED : sale committed in Redis
    CONFIRMED --> [*]
    CANCELLED --> [*]
    EXPIRED --> [*]
```

`OrderStateMachine` owns the transition table; `OrderRepository.transition` is a compare-and-set
(`UPDATE … WHERE state = :from`), so a payment callback and the sweeper racing on the same order cannot both win.

## Run it

```bash
docker compose up -d --build --wait          # postgres, redis, kafka (KRaft), elasticsearch, api :8080, indexer :9100
python3 scripts/seed_catalog.py --styles 100000
python3 scripts/wait_converged.py            # PostgreSQL vs Elasticsearch checksum

curl 'localhost:8080/v1/search?q=jeens&size=M&sort=price_asc'
curl localhost:8080/v1/styles/42
python3 scripts/flash_sale.py                # flash-sale stress test with assertions
python3 scripts/search_load.py               # search load test
python3 scripts/pdp_load.py                  # product page load + cache hit ratio
python3 scripts/chaos_indexer.py             # SIGKILL the indexer mid-stream, verify convergence
```

Tests:

```bash
cd api && mvn verify                         # unit tests + Testcontainers ITs (needs Docker)
cd indexer && go test ./...                  # unit tests (fake Elasticsearch on httptest)
KAFKA_BROKERS=localhost:29092 ES_URL=http://localhost:9200 go test -tags integration ./cmd/indexer
```

| Suite | Tests |
|---|---|
| Java unit (JUnit 5: pricing rules and engine, state machine, cart validation, search query builder, cursor codec, jittered TTL, single-flight, …) | 139 |
| Java integration (Testcontainers: PostgreSQL, Redis, Kafka, Elasticsearch) | 26 |
| Go unit (event decoding, ES client, pipeline: versioning, dedupe, retries, DLQ, shutdown) | 19 tests + 8 subtests |
| Go integration (real Kafka + Elasticsearch: shuffled, duplicated, stale, deleted and poison events) | 1 |

## Results

From the end-to-end CI job ([run 51330856421](https://github.com/yasaswinivardhireddy-png/drape/actions/runs/51330856421)):
the whole stack (PostgreSQL 17, Redis 7, Kafka 3.9 KRaft, Elasticsearch 8.17, the API and the indexer) and the load
generators share one 4-vCPU `ubuntu-24.04` GitHub runner, so the latencies are an upper bound, not a tuned benchmark.

| Measure | Result |
|---|---|
| Catalog | **100,000 styles, 668,777 SKUs** seeded through the API in 41.6 s (2,406 styles/s, each one a PostgreSQL write + outbox event); the Go indexer kept up: Elasticsearch matched PostgreSQL (count and version checksum) **1.3 s** after the last write |
| Flash sale | **3,000 buyers** (2,500 in the first wave from 500 concurrent clients, 15% double-clicks and 15% retries with the same `Idempotency-Key`, 4% declined cards, 6% abandoned payments) against **100 units** of the hot SKU plus 50 and 25 of two others, single- and multi-SKU carts: 3,235 checkout requests in 6.4 s (**507 req/s**, p50 849 ms, p99 2.4 s with every buyer racing at once) |
| No oversell | **100** orders confirmed for the hot SKU's 100 units, **0 oversold** units on any SKU; the 5 abandoned holds expired after the 15 s TTL and their stock went back on sale |
| Exactly one order per key | **0** idempotency keys with more than one order (886 replays returned the original order); **100** payment captures for **100** paid orders |
| Reconciliation | Redis stock + held + sold in PostgreSQL == units loaded, for every SKU: **ok** |
| Search | 60 s of mixed queries (free text with typos, filters, facets, sorts, deep pages) from 32 clients over the 100k-style index: **285 req/s**, p50 **102 ms**, p95 207 ms, p99 **277 ms**, 0 errors (Elasticsearch `took` p50 81 ms) |
| Search correctness | Typos `jeens`, `sneekers`, `kurtha`, `sare` → 10 of the top 10 hits in the right category; 20 pages of `search_after` → 2,000 hits, no duplicates; facets for brand, category, colour, size, gender, price and discount |
| Product page | 30 s of Zipf-distributed traffic over 20,000 styles from 32 clients: **3,735 req/s**, p50 **6.7 ms**, p99 **28 ms**, **90.3%** Redis hit ratio, 0 errors |
| Indexer chaos | 60 s of concurrent writes (34,266 price changes, 11,056 stock changes, 439 deletes over 3,000 styles; 763 writes/s) while the indexer was **SIGKILLed**, restarted, sent a poison message and later restarted gracefully: the index **converged 1.1 s** after the last write, **0** of the 3,000 touched styles differ from PostgreSQL in version or price, and the poison message landed on `catalog.changes.dlq` |

Test counts from the same run: **139** Java unit tests, **26** Java integration tests (Testcontainers), **19** Go unit
tests (+8 subtests) and **1** Go integration test against real Kafka and Elasticsearch.

**What the first CI runs caught.** The indexer's `run` function created its own signal-bound context and ignored the
one it was given, so cancelling it (as the integration test does on cleanup) never stopped it; the test hung until
the 10-minute timeout. The flash-sale integration test also corrected an assumption: loading a sale sets the
catalog stock to the sale quantity, so confirmed orders take it to zero, not to "original minus sold".

## License

MIT
