#!/usr/bin/env python3
"""Search load test against GET /v1/search on the seeded catalog, plus relevance/typo sanity checks.

Runs a mixed workload (full text with typos, filtered category browsing, facets, sorts, search_after pagination)
from --threads keep-alive connections for --seconds after a warm-up, and reports throughput and latency.
"""
import argparse
import random
import threading
import time
import urllib.parse
from collections import Counter

from drape_http import client, get_json, latency_summary, write_result

WORDS = ["jeans", "shirt", "kurta", "dress", "sneakers", "saree", "jacket", "hoodie", "tee", "chinos", "linen",
         "denim", "cotton", "silk", "running shoes", "maxi dress", "slim fit", "printed", "striped", "watch",
         "tote bag", "joggers", "polo", "bomber jacket", "anarkali", "loafers", "romper"]
TYPOS = ["jeens", "sneekers", "kurtha", "dres", "jaket", "shrit", "sare", "hodie", "chinoes", "lenin"]
COLOURS = ["Black", "White", "Navy Blue", "Blue", "Grey", "Olive", "Maroon", "Beige", "Red", "Pink"]
CATS = ["T-Shirts", "Shirts", "Jeans", "Trousers", "Kurtas", "Dresses", "Sneakers", "Jackets", "Sweatshirts"]
SIZES = ["S", "M", "L", "XL", "30", "32", "34", "UK8", "UK9"]
BRANDS = ["Northloom", "Denimora", "Kavya", "Saffron Thread", "Indigo Field", "Peakstride", "Rangoli", "Vastra"]
SORTS = ["relevance", "price_asc", "price_desc", "discount", "newest", "popularity"]


def query(rng):
    r = rng.random()
    p = {}
    if r < 0.40:
        p["q"] = rng.choice(TYPOS) if rng.random() < 0.2 else rng.choice(WORDS)
        if rng.random() < 0.3:
            p["colour"] = rng.choice(COLOURS)
    elif r < 0.65:
        p["category"] = rng.choice(CATS)
        p["size"] = rng.choice(SIZES)
        if rng.random() < 0.5:
            p["colour"] = rng.choice(COLOURS)
        lo = rng.choice([0, 500, 1000, 2000])
        p["minPrice"], p["maxPrice"] = lo, lo + rng.choice([500, 1000, 3000])
        p["sort"] = rng.choice(["popularity", "price_asc", "price_desc"])
    elif r < 0.85:
        p["q"] = rng.choice(WORDS)
        p["brand"] = rng.choice(BRANDS)
        p["minDiscount"] = rng.choice([10, 30, 50])
    else:
        p["category"] = rng.choice(CATS)
        p["sort"] = rng.choice(["newest", "discount"])
    return p


def search(params):
    t0 = time.perf_counter()
    status, body, _ = client().get("/v1/search?" + urllib.parse.urlencode(params, doseq=True))
    return status, body, (time.perf_counter() - t0) * 1000


def sanity():
    checks = {}
    for typo, category in [("jeens", "Jeans"), ("sneekers", "Sneakers"), ("kurtha", "Kurtas"), ("sare", "Sarees")]:
        hits = get_json("/v1/search?" + urllib.parse.urlencode({"q": typo, "pageSize": 10}))["hits"]
        share = sum(1 for h in hits if h["category"] == category) / max(1, len(hits))
        checks[f"{typo}->{category}"] = round(share, 2)
        assert share >= 0.8, f"typo '{typo}' returned {[h['name'] for h in hits]}"
    # deep pagination with search_after: no duplicates, stable order
    seen, cursor, pages = set(), None, 0
    params = {"category": "Jeans", "sort": "price_asc", "pageSize": 100}
    last_price = -1
    while pages < 20:
        body = get_json("/v1/search?" + urllib.parse.urlencode({**params, **({"cursor": cursor} if cursor else {})}))
        for h in body["hits"]:
            assert h["styleId"] not in seen, "duplicate across pages"
            assert h["pricePaise"] >= last_price, "not sorted"
            last_price = h["pricePaise"]
            seen.add(h["styleId"])
        cursor, pages = body["nextCursor"], pages + 1
        if not cursor:
            break
    checks["search_after_pages"] = pages
    checks["search_after_unique_hits"] = len(seen)
    facets = get_json("/v1/search?q=shirt")["facets"]
    assert facets["brand"] and facets["size"] and facets["price"], "facets missing"
    checks["facets"] = sorted(facets)
    total = get_json("/v1/search?pageSize=1&includeOutOfStock=true")["total"]
    checks["searchable_styles"] = total
    return checks


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--threads", type=int, default=32)
    ap.add_argument("--seconds", type=int, default=60)
    ap.add_argument("--warmup", type=int, default=10)
    args = ap.parse_args()

    checks = sanity()
    lat, took, codes, hits = [], [], Counter(), []
    lock = threading.Lock()
    measuring = threading.Event()
    stop = threading.Event()

    def worker(seed):
        rng = random.Random(seed)
        while not stop.is_set():
            p = query(rng)
            status, body, ms = search(p)
            follow = None
            if status == 200 and body.get("nextCursor") and rng.random() < 0.25:
                follow = search({**p, "cursor": body["nextCursor"]})
            if measuring.is_set():
                with lock:
                    for s, b, m in [(status, body, ms)] + ([follow] if follow else []):
                        codes[s] += 1
                        lat.append(m)
                        if s == 200:
                            took.append(b["tookMs"])
                            hits.append(b["total"])

    threads = [threading.Thread(target=worker, args=(i,), daemon=True) for i in range(args.threads)]
    for t in threads:
        t.start()
    time.sleep(args.warmup)
    measuring.set()
    t0 = time.monotonic()
    time.sleep(args.seconds)
    measuring.clear()
    elapsed = time.monotonic() - t0
    stop.set()
    for t in threads:
        t.join(timeout=30)

    ok = codes.get(200, 0)
    result = {
        "threads": args.threads,
        "seconds": round(elapsed, 1),
        "requests": sum(codes.values()),
        "requests_per_second": round(sum(codes.values()) / elapsed),
        "errors": sum(v for k, v in codes.items() if k != 200),
        "latency": latency_summary(lat),
        "es_took_p50_ms": latency_summary(took)["p50_ms"],
        "es_took_p99_ms": latency_summary(took)["p99_ms"],
        "median_total_hits": sorted(hits)[len(hits) // 2] if hits else 0,
        "checks": checks,
    }
    write_result("search_load", result)
    if result["errors"] > 0 or ok == 0:
        raise SystemExit(f"FAILED: {dict(codes)}")


if __name__ == "__main__":
    main()
