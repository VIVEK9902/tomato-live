import asyncio
from dataclasses import dataclass, field
import json
import time

import httpx

from .metrics import summarize


@dataclass
class SseStats:
    attempted: int = 0
    connected: int = 0
    peak_concurrent: int = 0
    current_concurrent: int = 0
    total_events: int = 0
    location_events: int = 0
    assignment_events: int = 0
    status_events: int = 0
    terminal_events: int = 0
    heartbeats: int = 0
    unexpected_disconnects: int = 0
    unauthorized_deliveries: int = 0
    reconnect_checked: int = 0
    reconnect_passed: int = 0
    snapshot_latencies_ms: list[float] = field(default_factory=list)
    _lock: asyncio.Lock = field(default_factory=asyncio.Lock)

    def to_dict(self) -> dict:
        return {
            "attempted": self.attempted,
            "successful_connections": self.connected,
            "peak_concurrent": self.peak_concurrent,
            "total_events": self.total_events,
            "location_events": self.location_events,
            "assignment_events": self.assignment_events,
            "status_events": self.status_events,
            "terminal_events": self.terminal_events,
            "heartbeats": self.heartbeats,
            "unexpected_disconnects": self.unexpected_disconnects,
            "unauthorized_deliveries": self.unauthorized_deliveries,
            "reconnect_checked": self.reconnect_checked,
            "reconnect_passed": self.reconnect_passed,
            "snapshot_latency_ms": summarize(self.snapshot_latencies_ms),
        }


class SseTracker:
    """Dedicated streaming client pool so long-lived SSE never starves REST calls."""

    def __init__(self, base_url: str, max_streams: int = 60):
        self.base_url = base_url.rstrip("/")
        self.stats = SseStats()
        limits = httpx.Limits(max_connections=max_streams, max_keepalive_connections=max_streams)
        self._http = httpx.AsyncClient(
            base_url=self.base_url,
            limits=limits,
            timeout=httpx.Timeout(connect=5.0, read=180.0, write=10.0, pool=10.0),
        )
        self._tasks: list[asyncio.Task] = []
        self._tracked_order_ids: set[str] = set()

    async def aclose(self) -> None:
        for t in self._tasks:
            if not t.done():
                t.cancel()
        if self._tasks:
            await asyncio.gather(*self._tasks, return_exceptions=True)
        await self._http.aclose()

    def track(self, order_id: str, customer_token: str) -> None:
        if order_id in self._tracked_order_ids:
            return
        self._tracked_order_ids.add(order_id)
        self._tasks.append(asyncio.create_task(self._consume(order_id, customer_token)))

    async def wait_all(self, timeout: float = 15.0) -> None:
        if not self._tasks:
            return
        try:
            await asyncio.wait_for(asyncio.gather(*self._tasks, return_exceptions=True), timeout=timeout)
        except asyncio.TimeoutError:
            pass

    async def _consume(self, order_id: str, customer_token: str) -> None:
        t_start = time.monotonic()
        saw_snapshot = False
        saw_terminal = False
        async with self.stats._lock:
            self.stats.attempted += 1

        try:
            async with self._http.stream(
                "GET",
                f"/api/orders/{order_id}/track",
                headers={"Authorization": f"Bearer {customer_token}", "Accept": "text/event-stream"},
            ) as resp:
                if resp.status_code != 200:
                    async with self.stats._lock:
                        self.stats.unexpected_disconnects += 1
                    return
                async with self.stats._lock:
                    self.stats.connected += 1
                    self.stats.current_concurrent += 1
                    if self.stats.current_concurrent > self.stats.peak_concurrent:
                        self.stats.peak_concurrent = self.stats.current_concurrent

                event_name = "message"
                data_lines: list[str] = []
                async for line in resp.aiter_lines():
                    if line == "":
                        if data_lines:
                            raw = "\n".join(data_lines)
                            try:
                                payload = json.loads(raw)
                            except Exception:
                                payload = {}
                            now = time.monotonic()
                            async with self.stats._lock:
                                self.stats.total_events += 1
                                if isinstance(payload, dict) and payload.get("order_id") not in (None, order_id):
                                    self.stats.unauthorized_deliveries += 1
                                if event_name == "snapshot" and not saw_snapshot:
                                    saw_snapshot = True
                                    self.stats.snapshot_latencies_ms.append((now - t_start) * 1000.0)
                                elif event_name == "location":
                                    self.stats.location_events += 1
                                elif event_name == "rider_assigned":
                                    self.stats.assignment_events += 1
                                elif event_name == "status":
                                    self.stats.status_events += 1
                                elif event_name in ("delivered", "cancelled"):
                                    self.stats.terminal_events += 1
                                    saw_terminal = True
                                if event_name == "snapshot" and payload.get("status") in ("DELIVERED", "CANCELLED"):
                                    saw_terminal = True
                            event_name = "message"
                            data_lines = []
                    elif line.startswith(":"):
                        if "heartbeat" in line:
                            async with self.stats._lock:
                                self.stats.heartbeats += 1
                    elif line.startswith("event:"):
                        event_name = line[6:].strip()
                    elif line.startswith("data:"):
                        data_lines.append(line[5:].strip())
        except asyncio.CancelledError:
            raise
        except Exception:
            if not saw_terminal:
                async with self.stats._lock:
                    self.stats.unexpected_disconnects += 1
        finally:
            if self.stats.current_concurrent > 0:
                async with self.stats._lock:
                    if self.stats.current_concurrent > 0:
                        self.stats.current_concurrent -= 1
            if not saw_terminal and not asyncio.current_task().cancelled():
                async with self.stats._lock:
                    self.stats.unexpected_disconnects += 1

    async def verify_reconnect(self, order_id: str, customer_token: str) -> bool:
        async with self.stats._lock:
            self.stats.reconnect_checked += 1
        try:
            async with self._http.stream(
                "GET",
                f"/api/orders/{order_id}/track",
                headers={"Authorization": f"Bearer {customer_token}", "Accept": "text/event-stream"},
            ) as resp:
                if resp.status_code != 200:
                    return False
                data_lines: list[str] = []
                async for line in resp.aiter_lines():
                    if line == "" and data_lines:
                        payload = json.loads("\n".join(data_lines))
                        ok = payload.get("status") == "DELIVERED" and payload.get("rider_location") is None
                        if ok:
                            async with self.stats._lock:
                                self.stats.reconnect_passed += 1
                        return ok
                    elif line.startswith("data:"):
                        data_lines.append(line[5:].strip())
        except Exception:
            return False
        return False
