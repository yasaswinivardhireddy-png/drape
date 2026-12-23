#!/usr/bin/env python3
"""Waits until Elasticsearch has converged to PostgreSQL: same live-style count and the same sum of versions.

    python scripts/wait_converged.py --timeout 900 --name seed_convergence
"""
import argparse
import time

from drape_http import get_json, write_result


def converged():
    c = get_json("/v1/admin/catalog/checksum")
    return c, bool(c["converged"])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--timeout", type=int, default=900)
    ap.add_argument("--name", default="convergence")
    ap.add_argument("--since", type=float, default=None, help="epoch seconds the writes started")
    args = ap.parse_args()
    start = args.since or time.time()
    deadline = time.monotonic() + args.timeout
    last_print = 0
    while True:
        c, ok = converged()
        if ok:
            break
        if time.monotonic() > deadline:
            raise SystemExit(f"NOT CONVERGED after {args.timeout}s: {c}")
        if time.monotonic() - last_print > 10:
            print(f"waiting: pg={c['pgStyles']}/{c['pgVersionSum']} es={c['esDocs']}/{c['esVersionSum']}", flush=True)
            last_print = time.monotonic()
        time.sleep(1)
    seconds = time.time() - start
    write_result(args.name, {"converged": True, "styles": c["pgStyles"], "version_sum": c["pgVersionSum"],
                             "seconds_since_start": round(seconds, 1)})


if __name__ == "__main__":
    main()
