import asyncio
import time
from typing import Any

import httpx

from .metrics import MetricsCollector


class ApiClient:
    """Bounded async HTTP client; never logs tokens, Authorization headers, or secrets."""

    def __init__(self, base_url: str, metrics: MetricsCollector, max_connections: int = 80, timeout: float = 15.0):
        self.base_url = base_url.rstrip("/")
        self.metrics = metrics
        limits = httpx.Limits(max_connections=max_connections, max_keepalive_connections=min(40, max_connections))
        self._http = httpx.AsyncClient(base_url=self.base_url, limits=limits, timeout=httpx.Timeout(timeout, connect=5.0))

    async def aclose(self) -> None:
        await self._http.aclose()

    async def request_json(
        self,
        method: str,
        path: str,
        *,
        metric_name: str,
        json_body: dict[str, Any] | None = None,
        raw_body: bytes | None = None,
        token: str | None = None,
        headers: dict[str, str] | None = None,
        expected_statuses: tuple[int, ...] = (200,),
        safe_retry: bool = False,
        max_retries: int = 2,
    ) -> tuple[int | None, Any, float]:
        hdrs = {"Accept": "application/json"}
        if token:
            hdrs["Authorization"] = f"Bearer {token}"
        if json_body is not None or raw_body is not None:
            hdrs["Content-Type"] = "application/json"
        if headers:
            hdrs.update(headers)

        attempts = (max_retries + 1) if safe_retry else 1
        for attempt in range(attempts):
            t0 = time.monotonic()
            try:
                resp = await self._http.request(method, path, json=json_body, content=raw_body, headers=hdrs)
                dt_ms = (time.monotonic() - t0) * 1000.0
                self.metrics.record_latency(metric_name, dt_ms)
                parsed: Any = None
                if resp.content:
                    try:
                        parsed = resp.json()
                    except Exception:
                        parsed = resp.text[:200]
                ok = resp.status_code in expected_statuses
                if ok:
                    self.metrics.record_http(True, resp.status_code)
                    return resp.status_code, parsed, dt_ms
                if safe_retry and resp.status_code in (502, 503, 504) and attempt + 1 < attempts:
                    self.metrics.record_retry()
                    await asyncio.sleep(0.15 * (attempt + 1))
                    continue
                detail = ""
                if isinstance(parsed, dict) and "error" in parsed and isinstance(parsed["error"], dict):
                    detail = f"{parsed['error'].get('code')}: {parsed['error'].get('message')}"
                else:
                    detail = str(path)
                self.metrics.record_http(False, resp.status_code, detail)
                return resp.status_code, parsed, dt_ms
            except httpx.TimeoutException as exc:
                dt_ms = (time.monotonic() - t0) * 1000.0
                if safe_retry and attempt + 1 < attempts:
                    self.metrics.record_retry()
                    await asyncio.sleep(0.15 * (attempt + 1))
                    continue
                self.metrics.record_network_error(True, f"{method} {path} ({type(exc).__name__})")
                return None, None, dt_ms
            except httpx.HTTPError as exc:
                dt_ms = (time.monotonic() - t0) * 1000.0
                if safe_retry and attempt + 1 < attempts:
                    self.metrics.record_retry()
                    await asyncio.sleep(0.15 * (attempt + 1))
                    continue
                self.metrics.record_network_error(False, f"{method} {path} ({type(exc).__name__})")
                return None, None, dt_ms
        return None, None, 0.0
