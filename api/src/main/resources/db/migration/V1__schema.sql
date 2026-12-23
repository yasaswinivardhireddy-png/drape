-- Catalog: PostgreSQL is the source of truth; Elasticsearch and the Redis product-page cache are projections.
CREATE TABLE style (
    id          BIGSERIAL PRIMARY KEY,
    name        TEXT        NOT NULL,
    brand       TEXT        NOT NULL,
    category    TEXT        NOT NULL,
    gender      TEXT        NOT NULL,
    description TEXT        NOT NULL DEFAULT '',
    mrp_paise   BIGINT      NOT NULL CHECK (mrp_paise > 0),
    price_paise BIGINT      NOT NULL CHECK (price_paise > 0),
    attributes  JSONB       NOT NULL DEFAULT '{}',
    popularity  INT         NOT NULL DEFAULT 0,
    version     BIGINT      NOT NULL DEFAULT 1,
    deleted     BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (price_paise <= mrp_paise)
);

CREATE TABLE sku (
    sku_id   TEXT PRIMARY KEY,
    style_id BIGINT NOT NULL REFERENCES style (id),
    size     TEXT   NOT NULL,
    colour   TEXT   NOT NULL,
    stock    INT    NOT NULL CHECK (stock >= 0),
    UNIQUE (style_id, colour, size)
);
CREATE INDEX sku_style_idx ON sku (style_id);

-- Transactional outbox: written in the same transaction as the catalog change, relayed to Kafka.
CREATE TABLE outbox (
    id           BIGSERIAL PRIMARY KEY,
    aggregate_id BIGINT      NOT NULL,
    event_type   TEXT        NOT NULL,
    payload      TEXT        NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ
);
CREATE INDEX outbox_unpublished_idx ON outbox (id) WHERE published_at IS NULL;

-- Checkout
CREATE TABLE orders (
    id              BIGSERIAL PRIMARY KEY,
    user_id         TEXT        NOT NULL,
    idempotency_key TEXT        NOT NULL,
    request_hash    TEXT        NOT NULL,
    state           TEXT        NOT NULL,
    mrp_paise       BIGINT,
    payable_paise   BIGINT,
    pricing         JSONB,
    failure_reason  TEXT,
    reserved_until  TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (user_id, idempotency_key)
);
CREATE INDEX orders_state_idx ON orders (state, created_at);

CREATE TABLE order_line (
    order_id         BIGINT NOT NULL REFERENCES orders (id),
    sku_id           TEXT   NOT NULL,
    qty              INT    NOT NULL CHECK (qty > 0),
    unit_price_paise BIGINT NOT NULL,
    PRIMARY KEY (order_id, sku_id)
);

CREATE TABLE order_transition (
    id         BIGSERIAL PRIMARY KEY,
    order_id   BIGINT      NOT NULL REFERENCES orders (id),
    from_state TEXT        NOT NULL,
    to_state   TEXT        NOT NULL,
    reason     TEXT,
    at         TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX order_transition_order_idx ON order_transition (order_id);

-- Stock put on sale; reconciliation checks Redis + orders against it.
CREATE TABLE flash_sale_stock (
    sku_id      TEXT PRIMARY KEY REFERENCES sku (sku_id),
    initial_qty INT         NOT NULL CHECK (initial_qty >= 0),
    loaded_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
