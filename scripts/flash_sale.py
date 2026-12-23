#!/usr/bin/env python3
"""Flash-sale stress test: thousands of buyers race for a few hundred units.

Wave 1: --buyers buyers hit POST /v1/checkout at once (hot SKU + multi-SKU carts). Some double-click (two concurrent
requests with the same Idempotency-Key), some retry after the response, some get declined, some abandon payment.
Then the abandoned holds expire (reservation TTL) and their units go back on sale; wave 2 buys them.
Asserts: zero oversell, zero duplicate orders, one order per idempotency key, payments == paid orders, and the
reconciler (Redis stock + holds + PostgreSQL orders == initial stock) passes.
"""
import argparse
import random
import threading
import time
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor

from drape_http import client, get_json, latency_summary, post_json, wait_until, write_result

lock = threading.Lock()
orders_by_key = defaultdict(set)
statuses = Counter()
latencies = []
requests_sent = 0


def checkout(user, key, cart, token):
    global requests_sent
    body = {"items": [{"skuId": s, "qty": q} for s, q in cart.items()], "payment": {"token": token}}
    headers = {"X-User-Id": user, "Idempotency-Key": key}
    for attempt in range(5):
        t0 = time.perf_counter()
        try:
            status, order, _ = client().post("/v1/checkout", body, headers=headers)
        except OSError:
            time.sleep(0.2 * (attempt + 1))  # network error: retry with the same key, which is safe
            continue
        ms = (time.perf_counter() - t0) * 1000
        with lock:
            requests_sent += 1
            latencies.append(ms)
            statuses[status] += 1
            if order and "orderId" in order:
                orders_by_key[(user, key)].add(order["orderId"])
        if status >= 500 or status == 429:
            time.sleep(0.2 * (attempt + 1))
            continue
        return status, order
    raise RuntimeError(f"checkout for {user} kept failing")


def buyer(i, wave, skus, rng_seed, abandon_rate, decline_rate):
    rng = random.Random(rng_seed * 1_000_003 + i)
    hot, b, c = skus
    roll = rng.random()
    cart = {hot: 1} if roll < 0.65 else ({hot: 1, b: 1} if roll < 0.9 else {hot: 1, b: 1, c: 2})
    r = rng.random()
    token = "tok_decline" if r < decline_rate else ("tok_abandon" if r < decline_rate + abandon_rate else "tok_ok")
    user, key = f"w{wave}-buyer-{i}", f"order-{wave}-{i}"
    behaviour = rng.random()
    if behaviour < 0.15:
        # double click: two identical requests in flight at once
        t = threading.Thread(target=checkout, args=(user, key, cart, token))
        t.start()
        status, order = checkout(user, key, cart, token)
        t.join()
    else:
        status, order = checkout(user, key, cart, token)
        if behaviour < 0.30:
            checkout(user, key, cart, token)  # client retry after a timeout it imagined
    return user, order["orderId"], token


def run_wave(wave, n, threads, skus, seed, abandon_rate, decline_rate):
    t0 = time.monotonic()
    with ThreadPoolExecutor(threads) as pool:
        results = list(pool.map(lambda i: buyer(i, wave, skus, seed, abandon_rate, decline_rate), range(n)))
    return results, time.monotonic() - t0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--buyers", type=int, default=2500)
    ap.add_argument("--second-wave", type=int, default=500)
    ap.add_argument("--threads", type=int, default=500)
    ap.add_argument("--hot-units", type=int, default=100)
    ap.add_argument("--abandon-rate", type=float, default=0.06)
    ap.add_argument("--decline-rate", type=float, default=0.04)
    ap.add_argument("--hold-ttl", type=float, default=15, help="the API's DRAPE_RESERVATION_TTL in seconds")
    ap.add_argument("--seed", type=int, default=7)
    args = ap.parse_args()

    style = post_json("/v1/styles", {
        "name": "Drop 01 Limited Edition Retro Sneakers", "brand": "Peakstride", "category": "Sneakers",
        "gender": "Men", "description": "Flash sale drop", "mrpPaise": 999900, "pricePaise": 499900,
        "attributes": {"drop": "01"}, "popularity": 0,
        "skus": [{"size": s, "colour": "White", "stock": 0} for s in ("UK8", "UK9", "UK10")]})
    hot, b, c = (s["skuId"] for s in style["sizes"])
    initial = {hot: args.hot_units, b: args.hot_units // 2, c: args.hot_units // 4}
    post_json("/v1/admin/flash-sale", initial)

    payments_before = get_json("/v1/admin/payments/stats")
    stats_before = get_json("/v1/admin/orders/stats")

    wave1, wave1_s = run_wave(1, args.buyers, args.threads, (hot, b, c), args.seed, args.abandon_rate,
                              args.decline_rate)
    wave1_requests, wave1_latency = requests_sent, latency_summary(latencies)
    pending = [(u, oid) for u, oid, token in wave1 if token == "tok_abandon" and state(u, oid) == "RESERVED"]

    # abandoned payments: holds expire and the units go back on sale
    expiry_s = wait_until("abandoned holds to expire", lambda: all(
        state(u, oid) == "EXPIRED" for u, oid in pending), timeout_s=args.hold_ttl * 6) if pending else 0.0
    released = get_json("/v1/admin/reconcile")

    wave2, _ = run_wave(2, args.second_wave, min(args.threads, args.second_wave), (hot, b, c), args.seed + 1, 0, 0)

    reconcile = get_json("/v1/admin/reconcile")
    stats = get_json("/v1/admin/orders/stats")
    payments = get_json("/v1/admin/payments/stats")
    per_sku = {r["skuId"]: r for r in reconcile["skus"] if r["skuId"] in initial}

    by_state = Counter(state(u, oid) for u, oid, _ in wave1 + wave2)
    keys_with_many_orders = sum(1 for ids in orders_by_key.values() if len(ids) > 1)
    confirmed_hot = per_sku[hot]["confirmed"]
    oversell = sum(max(0, r["confirmed"] - r["initial"]) for r in per_sku.values())
    captures = payments["captures"] - payments_before["captures"]
    paid_orders = sum(stats["byState"].get(s, 0) - stats_before["byState"].get(s, 0) for s in ("PAID", "CONFIRMED"))

    result = {
        "buyers": args.buyers + args.second_wave,
        "wave1_buyers": args.buyers,
        "client_threads": args.threads,
        "units": initial,
        "hot_units": args.hot_units,
        "wave1_http_requests": wave1_requests,
        "wave1_seconds": round(wave1_s, 2),
        "wave1_requests_per_second": round(wave1_requests / wave1_s),
        "wave1_latency": wave1_latency,
        "http_status_counts": dict(sorted(statuses.items())),
        "final_order_state_by_buyer": dict(sorted(by_state.items())),
        "abandoned_holds_expired": len(pending),
        "seconds_to_expire_abandoned": round(expiry_s, 1),
        "available_after_expiry": {k: per_sku_val(released, k) for k in initial},
        "confirmed_units": {k: r["confirmed"] for k, r in per_sku.items()},
        "hot_sku_sold_out": confirmed_hot == args.hot_units,
        "oversell": oversell,
        "idempotency_keys_with_more_than_one_order": keys_with_many_orders,
        "duplicate_idempotency_keys_in_db": stats["duplicateIdempotencyKeys"],
        "payment_captures": captures,
        "paid_orders": paid_orders,
        "reconcile_ok": reconcile["ok"],
    }
    write_result("flash_sale", result)
    failures = []
    if oversell != 0:
        failures.append("oversold")
    if keys_with_many_orders or stats["duplicateIdempotencyKeys"]:
        failures.append("duplicate orders")
    if not reconcile["ok"]:
        failures.append("reconciliation failed")
    if captures != paid_orders:
        failures.append(f"captures {captures} != paid orders {paid_orders}")
    if not result["hot_sku_sold_out"]:
        failures.append("hot SKU did not sell out")
    if any(r["oversold"] for r in per_sku.values()):
        failures.append("reconciler flagged oversell")
    if failures:
        raise SystemExit("FAILED: " + ", ".join(failures))
    print("flash sale OK")


def state(user, order_id):
    status, order, _ = client().get(f"/v1/orders/{order_id}", headers={"X-User-Id": user})
    if status != 200:
        raise RuntimeError(f"order {order_id}: {status}")
    return order["state"]


def per_sku_val(report, sku):
    for r in report["skus"]:
        if r["skuId"] == sku:
            return r["available"]
    return None


if __name__ == "__main__":
    main()
