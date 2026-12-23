#!/usr/bin/env python3
"""Indexer chaos check: hammer the catalog with writes while the Go indexer is SIGKILLed and restarted (and later
restarted gracefully), inject a poison message, then verify Elasticsearch converges to PostgreSQL: same live-style
count and version sum, and every touched style has PostgreSQL's latest version and price in the index.
"""
import argparse
import random
import subprocess
import threading
import time
from collections import Counter

from drape_http import client, get_json, metric, post_json, prometheus, wait_until, write_result

INDEXER_METRICS = "http://localhost:9100/metrics"


def compose(*args, stdin=None):
    print("+ docker compose", " ".join(args), flush=True)
    subprocess.run(["docker", "compose", *args], check=True, input=stdin, text=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--seconds", type=int, default=60)
    ap.add_argument("--threads", type=int, default=8)
    ap.add_argument("--styles", type=int, default=3000, help="how many distinct styles to write to")
    args = ap.parse_args()

    ids = get_json(f"/v1/admin/catalog/sample?n={args.styles}")
    touched, ops = set(), Counter()
    lock = threading.Lock()
    stop = threading.Event()

    def writer(seed):
        rng = random.Random(seed)
        c = client()
        while not stop.is_set():
            sid = rng.choice(ids)
            status, style, _ = c.get(f"/v1/styles/{sid}")
            if status != 200:
                continue  # deleted by another writer
            r = rng.random()
            if r < 0.01:
                status, _, _ = c.request("DELETE", f"/v1/styles/{sid}")
                op = "delete"
            elif r < 0.25 and style["sizes"]:
                sku = rng.choice(style["sizes"])["skuId"]
                status, _, _ = c.request("PUT", f"/v1/skus/{sku}/stock", body={"stock": rng.randint(0, 40)})
                op = "stock"
            else:
                price = rng.randint(style["mrpPaise"] // 200, style["mrpPaise"] // 100) * 100
                status, _, _ = c.request("PATCH", f"/v1/styles/{sid}",
                                         body={"pricePaise": price, "popularity": rng.randint(0, 5000)})
                op = "price"
            with lock:
                if status < 300:
                    ops[op] += 1
                    touched.add(sid)
                else:
                    ops[f"{op}_http_{status}"] += 1

    threads = [threading.Thread(target=writer, args=(i,), daemon=True) for i in range(args.threads)]
    t0 = time.monotonic()
    for t in threads:
        t.start()

    timeline = []
    time.sleep(args.seconds / 4)
    compose("kill", "-s", "SIGKILL", "indexer")
    timeline.append(("indexer SIGKILL", round(time.monotonic() - t0, 1)))
    time.sleep(5)
    compose("start", "indexer")
    timeline.append(("indexer started", round(time.monotonic() - t0, 1)))
    # a message that is not a valid catalog event must be dead-lettered, not block the partition
    compose("exec", "-T", "kafka", "/opt/kafka/bin/kafka-console-producer.sh", "--bootstrap-server",
            "localhost:9092", "--topic", "catalog.changes", stdin="this is not an event\n")
    timeline.append(("poison message produced", round(time.monotonic() - t0, 1)))
    time.sleep(args.seconds / 4)
    compose("restart", "-t", "10", "indexer")
    timeline.append(("indexer graceful restart (SIGTERM)", round(time.monotonic() - t0, 1)))
    time.sleep(max(0.0, args.seconds - (time.monotonic() - t0)))
    stop.set()
    for t in threads:
        t.join(timeout=30)
    writes_done = time.monotonic()
    write_seconds = writes_done - t0

    convergence = wait_until("index convergence", lambda: get_json("/v1/admin/catalog/checksum")["converged"],
                             timeout_s=300, interval_s=0.5)
    checksum = get_json("/v1/admin/catalog/checksum")
    mismatches = []
    touched_ids = sorted(touched)
    for i in range(0, len(touched_ids), 1000):
        mismatches += post_json("/v1/admin/catalog/versions", touched_ids[i:i + 1000])["mismatches"]
    m = wait_until_metrics()
    dlq = subprocess.run(["docker", "compose", "exec", "-T", "kafka", "/opt/kafka/bin/kafka-console-consumer.sh",
                          "--bootstrap-server", "localhost:9092", "--topic", "catalog.changes.dlq",
                          "--from-beginning", "--max-messages", "1", "--timeout-ms", "30000"],
                         capture_output=True, text=True)
    poison_dead_lettered = "this is not an event" in dlq.stdout
    result = {
        "write_seconds": round(write_seconds, 1),
        "writes": dict(ops),
        "writes_per_second": round(sum(v for k, v in ops.items() if "_http_" not in k) / write_seconds),
        "styles_touched": len(touched),
        "timeline": timeline,
        "seconds_to_converge_after_last_write": round(convergence, 1),
        "converged": checksum["converged"],
        "pg_styles": checksum["pgStyles"],
        "es_docs": checksum["esDocs"],
        "touched_styles_mismatched": len(mismatches),
        "poison_message_dead_lettered": poison_dead_lettered,
        "indexer_since_last_restart": {
            "applied": metric(m, "indexer_events_total", result="applied"),
            "stale_ignored": metric(m, "indexer_events_total", result="stale"),
            "deduped_in_batch": metric(m, "indexer_events_total", result="deduped"),
            "dead_lettered": metric(m, "indexer_dead_lettered_total"),
            "bulk_retries": metric(m, "indexer_retries_total"),
        },
    }
    write_result("chaos_indexer", result)
    if mismatches:
        print("first mismatches:", mismatches[:5])
        raise SystemExit("FAILED: index did not converge for every touched style")
    if not poison_dead_lettered:
        raise SystemExit("FAILED: poison message not found on the dead-letter topic")


def wait_until_metrics():
    out = {}

    def ok():
        out.update(prometheus(INDEXER_METRICS))
        return True

    wait_until("indexer metrics", ok, timeout_s=30)
    return out


if __name__ == "__main__":
    main()
