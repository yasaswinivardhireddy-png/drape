"""Small stdlib-only HTTP helpers shared by the end-to-end scripts."""
import http.client
import json
import os
import statistics
import threading
import time
import urllib.parse

API = os.environ.get("DRAPE_API", "http://localhost:8080")


class Client:
    """A keep-alive HTTP/1.1 connection; one per thread."""

    def __init__(self, base=API, timeout=30):
        u = urllib.parse.urlparse(base)
        self.host, self.port, self.timeout = u.hostname, u.port or 80, timeout
        self.conn = None

    def request(self, method, path, body=None, headers=None):
        h = {"Accept": "application/json"}
        if body is not None:
            body = json.dumps(body)
            h["Content-Type"] = "application/json"
        h.update(headers or {})
        for attempt in range(2):
            if self.conn is None:
                self.conn = http.client.HTTPConnection(self.host, self.port, timeout=self.timeout)
            try:
                self.conn.request(method, path, body=body, headers=h)
                r = self.conn.getresponse()
                data = r.read()
                return r.status, (json.loads(data) if data else None), dict(r.getheaders())
            except (http.client.HTTPException, ConnectionError, OSError):
                self.conn.close()
                self.conn = None
                if attempt == 1:
                    raise
        raise AssertionError("unreachable")

    def get(self, path, **kw):
        return self.request("GET", path, **kw)

    def post(self, path, body, **kw):
        return self.request("POST", path, body=body, **kw)


_local = threading.local()


def client():
    c = getattr(_local, "client", None)
    if c is None:
        c = _local.client = Client()
    return c


def get_json(path):
    status, body, _ = Client().get(path)
    if status != 200:
        raise RuntimeError(f"GET {path} -> {status} {body}")
    return body


def post_json(path, payload):
    status, body, _ = Client(timeout=120).post(path, payload)
    if status >= 300:
        raise RuntimeError(f"POST {path} -> {status} {body}")
    return body


def percentile(values, p):
    if not values:
        return 0.0
    s = sorted(values)
    k = (len(s) - 1) * p / 100
    lo, hi = int(k), min(int(k) + 1, len(s) - 1)
    return s[lo] + (s[hi] - s[lo]) * (k - lo)


def latency_summary(ms):
    return {
        "count": len(ms),
        "p50_ms": round(percentile(ms, 50), 1),
        "p95_ms": round(percentile(ms, 95), 1),
        "p99_ms": round(percentile(ms, 99), 1),
        "max_ms": round(max(ms), 1) if ms else 0,
        "mean_ms": round(statistics.fmean(ms), 1) if ms else 0,
    }


def wait_until(what, predicate, timeout_s, interval_s=1.0):
    start = time.monotonic()
    while True:
        try:
            if predicate():
                return time.monotonic() - start
        except Exception as e:  # services may still be starting
            last = e
        if time.monotonic() - start > timeout_s:
            raise TimeoutError(f"timed out after {timeout_s}s waiting for {what}")
        time.sleep(interval_s)


def write_result(name, data):
    os.makedirs("results", exist_ok=True)
    with open(os.path.join("results", name + ".json"), "w") as f:
        json.dump(data, f, indent=2)
    print(json.dumps(data, indent=2))


def prometheus(url):
    """Parses a Prometheus text exposition into {(name, frozenset(labels)): value}."""
    u = urllib.parse.urlparse(url)
    conn = http.client.HTTPConnection(u.hostname, u.port, timeout=10)
    conn.request("GET", u.path)
    text = conn.getresponse().read().decode()
    out = {}
    for line in text.splitlines():
        if not line or line.startswith("#"):
            continue
        metric, _, value = line.rpartition(" ")
        name, labels = metric, frozenset()
        if "{" in metric:
            name, rest = metric.split("{", 1)
            pairs = [p for p in rest.rstrip("}").split(",") if "=" in p]
            labels = frozenset((k, v.strip('"')) for k, v in (p.split("=", 1) for p in pairs))
        try:
            out[(name, labels)] = float(value)
        except ValueError:
            pass
    return out


def metric(metrics, name, **labels):
    want = set(labels.items())
    return sum(v for (n, ls), v in metrics.items() if n == name and want <= set(ls))
