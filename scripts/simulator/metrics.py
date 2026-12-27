from dataclasses import dataclass, field
import math
import threading


def summarize(samples: list[float]) -> dict[str, float]:
    if not samples:
        return {"count": 0, "min": 0.0, "avg": 0.0, "p50": 0.0, "p95": 0.0, "p99": 0.0, "max": 0.0}
    s = sorted(samples)
    n = len(s)

    def pct(p: float) -> float:
        idx = min(n - 1, max(0, math.ceil(p * n) - 1))
        return round(s[idx], 1)

    return {
        "count": n,
        "min": round(s[0], 1),
        "avg": round(sum(s) / n, 1),
        "p50": pct(0.50),
        "p95": pct(0.95),
        "p99": pct(0.99),
        "max": round(s[-1], 1),
    }


@dataclass
class MetricsCollector:
    _lock: threading.Lock = field(default_factory=threading.Lock)
    latencies: dict[str, list[float]] = field(default_factory=dict)
    total_http: int = 0
    successful_http: int = 0
    unexpected_http_errors: int = 0
    network_errors: int = 0
    timeouts: int = 0
    retries: int = 0
    error_samples: list[str] = field(default_factory=list)

    def record_latency(self, name: str, ms: float) -> None:
        with self._lock:
            self.latencies.setdefault(name, []).append(ms)

    def record_http(self, ok: bool, status: int | None = None, detail: str = "") -> None:
        with self._lock:
            self.total_http += 1
            if ok:
                self.successful_http += 1
            else:
                self.unexpected_http_errors += 1
                if len(self.error_samples) < 25:
                    self.error_samples.append(f"HTTP {status}: {detail[:160]}")

    def record_network_error(self, is_timeout: bool, detail: str = "") -> None:
        with self._lock:
            self.total_http += 1
            self.network_errors += 1
            if is_timeout:
                self.timeouts += 1
            if len(self.error_samples) < 25:
                self.error_samples.append(f"{'TIMEOUT' if is_timeout else 'NET_ERR'}: {detail[:160]}")

    def record_retry(self) -> None:
        with self._lock:
            self.retries += 1

    def snapshot_latencies(self) -> dict[str, dict[str, float]]:
        with self._lock:
            return {k: summarize(v) for k, v in sorted(self.latencies.items())}
