#!/usr/bin/env python3
"""Product detail page load: GET /v1/styles/{id} with a skewed (Zipf-like) popularity distribution.

Reports latency, throughput and the Redis cache hit ratio from the API's own Micrometer counters.
"""
import argparse
import random
import threading
import time
from collections import Counter

from drape_http import API, client, get_json, latency_summary, metric, prometheus, write_result


def counters():
    m = prometheus(API + "/actuator/prometheus")
    return {
        "hit": metric(m, "drape_pdp_cache_total", result="hit"),
        "miss": metric(m, "drape_pdp_cache_total", result="miss"),
        "coalesced": metric(m, "drape_pdp_cache_total", result="coalesced"),
        "db_loads": metric(m, "drape_pdp_db_loads_total"),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--threads", type=int, default=32)
    ap.add_argument("--seconds", type=int, default=30)
    ap.add_argument("--styles", type=int, default=20000)
    args = ap.parse_args()

    ids = get_json(f"/v1/admin/catalog/sample?n={args.styles}")
    weights = [1 / (rank + 1) ** 1.1 for rank in range(len(ids))]
    before = counters()
    lat, codes = [], Counter()
    lock = threading.Lock()
    stop = threading.Event()

    def worker(seed):
        rng = random.Random(seed)
        picks = rng.choices(ids, weights=weights, k=200_000)
        i = 0
        while not stop.is_set():
            t0 = time.perf_counter()
            status, _, _ = client().get(f"/v1/styles/{picks[i % len(picks)]}")
            ms = (time.perf_counter() - t0) * 1000
            i += 1
            with lock:
                lat.append(ms)
                codes[status] += 1

    threads = [threading.Thread(target=worker, args=(i,), daemon=True) for i in range(args.threads)]
    t0 = time.monotonic()
    for t in threads:
        t.start()
    time.sleep(args.seconds)
    stop.set()
    for t in threads:
        t.join(timeout=30)
    elapsed = time.monotonic() - t0
    after = counters()
    d = {k: after[k] - before[k] for k in after}
    lookups = d["hit"] + d["miss"] + d["coalesced"]
    result = {
        "threads": args.threads,
        "distinct_styles": len(ids),
        "requests": sum(codes.values()),
        "requests_per_second": round(sum(codes.values()) / elapsed),
        "errors": sum(v for k, v in codes.items() if k != 200),
        "latency": latency_summary(lat),
        "cache_hit_ratio": round(d["hit"] / lookups, 4) if lookups else None,
        "db_loads": int(d["db_loads"]),
        "coalesced": int(d["coalesced"]),
    }
    write_result("pdp_load", result)
    if result["errors"]:
        raise SystemExit(f"FAILED: {dict(codes)}")


if __name__ == "__main__":
    main()
