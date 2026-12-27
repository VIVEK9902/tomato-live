#!/usr/bin/env python3
"""Reusable async load & dispatch simulator for Tomato Live (Phase 11).

Never invokes POST /api/support/ask and never logs JWTs, secrets, or Authorization headers.
Reads PAYMENT_WEBHOOK_SECRET from the environment.
"""

import argparse
import asyncio
from datetime import datetime, timezone
import os
import random
import subprocess
import sys
import time
import uuid

from simulator.client import ApiClient
from simulator.config import PROFILE_DEFAULTS, SimulationConfig, validate_base_url
from simulator.invariants import evaluate_client_invariants, run_sql_audit
from simulator.metrics import MetricsCollector, summarize
from simulator.payments import build_signed_payment_request
from simulator.reporting import write_reports
from simulator.state import OrderRecord, RiderRecord, SimulationState
from simulator.tracking import SseTracker

KM_PER_LAT_DEG = 111.19492664455873


def move_towards(lat: float, lng: float, target_lat: float, target_lng: float, step_frac: float = 0.45) -> tuple[float, float]:
    return (
        lat + (target_lat - lat) * step_frac,
        lng + (target_lng - lng) * step_frac,
    )


def git_commit_short() -> str:
    try:
        return subprocess.check_output(["git", "rev-parse", "--short", "HEAD"], text=True, timeout=5).strip()
    except Exception:
        return "unknown"


def sample_docker_stats(container: str) -> dict[str, str]:
    try:
        out = subprocess.check_output(
            ["docker", "stats", "--no-stream", "--format", "{{.CPUPerc}}|{{.MemUsage}}", container],
            text=True,
            timeout=5,
        ).strip()
        if "|" in out:
            cpu, mem = out.split("|", 1)
            return {"cpu": cpu.strip(), "mem": mem.strip()}
    except Exception:
        pass
    return {}


async def rider_loop(
    rider: RiderRecord,
    cfg: SimulationConfig,
    client: ApiClient,
    state: SimulationState,
    stop_event: asyncio.Event,
    rng: random.Random,
    stagger_s: float,
) -> None:
    await asyncio.sleep(stagger_s)
    # Initial ping so rider is online immediately
    await client.request_json(
        "POST", f"/api/riders/{rider.rider_id}/location",
        metric_name="location_ping",
        json_body={"lat": round(rider.lat, 6), "lng": round(rider.lng, 6)},
        token=rider.token,
        expected_statuses=(200,),
    )

    last_ping = time.monotonic()
    while not stop_event.is_set():
        now = time.monotonic()
        # 1. Periodic ~5s location ping moving consistently along assigned order path
        if (now - last_ping) >= cfg.ping_interval_seconds:
            target = None
            async with state.lock:
                for oid in sorted(rider.active_orders):
                    rec = state.orders.get(oid)
                    if rec and rec.status == "READY":
                        target = (rec.pickup_lat, rec.pickup_lng)
                        break
                    if rec and rec.status == "PICKED_UP":
                        target = (rec.dest_lat, rec.dest_lng)
                        break
            if target is not None:
                rider.lat, rider.lng = move_towards(rider.lat, rider.lng, target[0], target[1], 0.45)
            else:
                rider.lat += rng.uniform(-0.0004, 0.0004)
                rider.lng += rng.uniform(-0.0004, 0.0004)
            await client.request_json(
                "POST", f"/api/riders/{rider.rider_id}/location",
                metric_name="location_ping",
                json_body={"lat": round(rider.lat, 6), "lng": round(rider.lng, 6)},
                token=rider.token,
                expected_statuses=(200,),
            )
            last_ping = time.monotonic()

        # 2. Poll active offers & accept sequentially (single-flight per rider prevents self-races)
        if not rider.in_flight_accept and len(rider.active_orders) < rider.capacity:
            st, body, _ = await client.request_json(
                "GET", f"/api/riders/{rider.rider_id}/offers",
                metric_name="offer_poll",
                token=rider.token,
                expected_statuses=(200,),
                safe_retry=True,
                max_retries=1,
            )
            if st == 200 and isinstance(body, dict):
                offers = body.get("offers", [])
                for offer in offers:
                    if stop_event.is_set():
                        break
                    offer_id = offer.get("offer_id")
                    order_id = offer.get("order_id")
                    if not offer_id or not order_id:
                        continue
                    async with state.lock:
                        if order_id not in state.orders:
                            continue
                        rec = state.orders[order_id]
                        if offer_id not in state.observed_offer_ids:
                            state.observed_offer_ids.add(offer_id)
                            if rec.first_offer_seen_mono is None:
                                rec.first_offer_seen_mono = time.monotonic()
                    rider.in_flight_accept = True
                    try:
                        ast, abody, _ = await client.request_json(
                            "POST", f"/api/riders/{rider.rider_id}/offers/{offer_id}/accept",
                            metric_name="offer_accept",
                            token=rider.token,
                            expected_statuses=(200, 409),
                        )
                        if ast == 200 and isinstance(abody, dict):
                            async with state.lock:
                                state.accepted_offers_count += 1
                                rec = state.orders[order_id]
                                if rec.assigned_rider_id is not None and rec.assigned_rider_id != rider.rider_id:
                                    state.double_assignments += 1
                                rec.assigned_rider_id = rider.rider_id
                                rec.assigned_at_mono = time.monotonic()
                                rec.accepted_offer_ids.append(offer_id)
                                rider.active_orders.add(order_id)
                                occ = len(rider.active_orders)
                                if occ > rider.peak_occupancy:
                                    rider.peak_occupancy = occ
                                if occ > rider.capacity:
                                    state.capacity_violations += 1
                            if not state.hold_assignments:
                                asyncio.create_task(
                                    complete_order_delivery(order_id, rider, cfg, client, state)
                                )
                        elif ast == 409:
                            async with state.lock:
                                state.offer_accept_conflicts += 1
                    finally:
                        rider.in_flight_accept = False

        await asyncio.sleep(cfg.offer_poll_interval_seconds)


async def complete_order_delivery(
    order_id: str,
    rider: RiderRecord,
    cfg: SimulationConfig,
    client: ApiClient,
    state: SimulationState,
) -> None:
    await asyncio.sleep(cfg.pickup_delay_seconds)
    st, body, _ = await client.request_json(
        "POST", f"/api/orders/{order_id}/status",
        metric_name="order_pickup",
        json_body={"status": "PICKED_UP"},
        token=rider.token,
        expected_statuses=(200,),
    )
    if st != 200:
        return
    async with state.lock:
        rec = state.orders[order_id]
        rec.status = "PICKED_UP"
        rec.picked_up_at_mono = time.monotonic()

    await asyncio.sleep(cfg.delivery_delay_seconds)
    st2, _, _ = await client.request_json(
        "POST", f"/api/orders/{order_id}/status",
        metric_name="order_deliver",
        json_body={"status": "DELIVERED"},
        token=rider.token,
        expected_statuses=(200,),
    )
    if st2 != 200:
        return
    async with state.lock:
        rec = state.orders[order_id]
        rec.status = "DELIVERED"
        rec.delivered_at_mono = time.monotonic()
        if order_id in rider.active_orders:
            rider.active_orders.discard(order_id)
            state.released_count += 1


async def execute_order_intake(
    idx: int,
    scheduled_mono: float,
    customer: dict,
    restaurant: dict,
    rest_coords: tuple[float, float],
    dest_coords: tuple[float, float],
    total_str: str,
    webhook_secret: str,
    cfg: SimulationConfig,
    client: ApiClient,
    state: SimulationState,
    sse_tracker: SseTracker,
    track_this: bool,
) -> None:
    wait_s = scheduled_mono - time.monotonic()
    if wait_s > 0:
        await asyncio.sleep(wait_s)
    lag_ms = max(0.0, (time.monotonic() - scheduled_mono) * 1000.0)
    idem_key = f"{cfg.run_id}-ord-{idx}"
    async with state.lock:
        state.create_started += 1
        state.scheduling_lags_ms.append(lag_ms)

    st, body, _ = await client.request_json(
        "POST", "/api/orders",
        metric_name="order_create",
        json_body={
            "restaurant_id": restaurant["id"],
            "total": float(total_str),
            "delivery_location": {"lat": round(dest_coords[0], 6), "lng": round(dest_coords[1], 6)},
        },
        token=customer["token"],
        headers={"Idempotency-Key": idem_key},
        expected_statuses=(201,),
        safe_retry=True,
        max_retries=2,
    )
    if st != 201 or not isinstance(body, dict) or "id" not in body:
        return

    order_id = body["id"]
    rec = OrderRecord(
        order_id=order_id,
        customer_id=customer["id"],
        customer_token=customer["token"],
        restaurant_id=restaurant["id"],
        restaurant_token=restaurant["token"],
        total=total_str,
        pickup_lat=rest_coords[0],
        pickup_lng=rest_coords[1],
        dest_lat=dest_coords[0],
        dest_lng=dest_coords[1],
        idempotency_key=idem_key,
        status=body.get("status", "PLACED"),
    )
    async with state.lock:
        state.orders[order_id] = rec

    if track_this:
        sse_tracker.track(order_id, customer["token"])

    # Signed payment webhook
    _, raw_bytes, sig_hdr = build_signed_payment_request(order_id, total_str, webhook_secret)
    pst, _, _ = await client.request_json(
        "POST", "/api/payments/webhook",
        metric_name="payment_webhook",
        raw_body=raw_bytes,
        headers={"X-Signature": sig_hdr},
        expected_statuses=(200,),
    )
    if pst != 200:
        return
    async with state.lock:
        rec.paid = True

    # Restaurant ACCEPT
    ast, _, _ = await client.request_json(
        "POST", f"/api/orders/{order_id}/status",
        metric_name="order_accept",
        json_body={"status": "ACCEPTED"},
        token=restaurant["token"],
        expected_statuses=(200,),
    )
    if ast != 200:
        return
    async with state.lock:
        rec.status = "ACCEPTED"

    # Restaurant READY -> enters durable PostgreSQL dispatch queue
    rst, _, _ = await client.request_json(
        "POST", f"/api/orders/{order_id}/status",
        metric_name="order_ready",
        json_body={"status": "READY"},
        token=restaurant["token"],
        expected_statuses=(200,),
    )
    if rst != 200:
        return
    async with state.lock:
        rec.status = "READY"
        rec.ready_at_mono = time.monotonic()


async def run_simulation(cfg: SimulationConfig, webhook_secret: str) -> tuple[dict, bool]:
    rng = random.Random(cfg.seed)
    metrics = MetricsCollector()
    state = SimulationState()
    client = ApiClient(cfg.base_url, metrics, max_connections=max(60, cfg.riders))
    sse_tracker = SseTracker(cfg.base_url, max_streams=max(20, cfg.tracking_sample + 10))
    stop_riders = asyncio.Event()
    rider_tasks: list[asyncio.Task] = []
    saturation_info: dict = {}
    resource_samples: list[dict] = []

    run_start = time.monotonic()
    try:
        # 1. Provision synthetic actors
        st, actors, _ = await client.request_json(
            "POST", "/api/eval/actors",
            metric_name="actor_provision",
            json_body={
                "riders": cfg.riders,
                "restaurants": cfg.restaurants,
                "customers": cfg.customers,
                "near": {"lat": cfg.center_lat, "lng": cfg.center_lng},
                "rider_capacity": cfg.capacity,
            },
            expected_statuses=(200,),
        )
        if st != 200 or not isinstance(actors, dict):
            raise RuntimeError(f"Actor provisioning failed with status {st}")

        riders_json = actors["riders"]
        restaurants_json = actors["restaurants"]
        customers_json = actors["customers"]
        assert len(riders_json) == cfg.riders
        assert len(restaurants_json) == cfg.restaurants
        assert len(customers_json) == cfg.customers
        assert len({r["id"] for r in riders_json}) == cfg.riders
        assert all(r["capacity"] == cfg.capacity for r in riders_json)

        state.rider_ids_all = [r["id"] for r in riders_json]
        for idx, r in enumerate(riders_json):
            angle = (2.0 * 3.141592653589793 * idx) / max(1, cfg.riders)
            dist_deg = 0.004 + (idx % 5) * 0.0015
            state.riders[r["id"]] = RiderRecord(
                rider_id=r["id"],
                token=r["token"],
                capacity=r["capacity"],
                lat=cfg.center_lat + dist_deg * (0.8 if idx % 2 == 0 else -0.8),
                lng=cfg.center_lng + dist_deg * (0.6 if idx % 3 == 0 else -0.6),
            )

        # Start independent rider loops (staggered to avoid artificial burst)
        if cfg.profile == "saturation":
            state.hold_assignments = True
        for idx, r in enumerate(state.riders.values()):
            stagger = (idx / max(1, cfg.riders)) * min(cfg.ping_interval_seconds, 2.0)
            rider_tasks.append(asyncio.create_task(rider_loop(r, cfg, client, state, stop_riders, rng, stagger)))
        # Allow initial rider pings to settle
        await asyncio.sleep(2.5)

        # 2. Schedule orders across monotonic injection window
        inj_start = time.monotonic()
        state.orders_scheduled = cfg.orders
        track_indices = set(range(min(cfg.tracking_sample, cfg.orders)))
        rest_coords_map = {
            rest["id"]: (cfg.center_lat + (i % 3) * 0.001, cfg.center_lng + (i % 2) * 0.001)
            for i, rest in enumerate(restaurants_json)
        }
        intake_tasks: list[asyncio.Task] = []
        for idx in range(cfg.orders):
            sched = inj_start + (idx * (cfg.duration_seconds / max(1, cfg.orders)))
            cust = customers_json[idx % len(customers_json)]
            rest = restaurants_json[idx % len(restaurants_json)]
            dest = (
                cfg.center_lat + rng.uniform(-0.012, 0.012),
                cfg.center_lng + rng.uniform(-0.012, 0.012),
            )
            total_str = f"{150 + (idx % 12) * 25 + rng.randint(0, 99) / 100:.2f}"
            intake_tasks.append(asyncio.create_task(execute_order_intake(
                idx, sched, cust, rest, rest_coords_map[rest["id"]], dest,
                total_str, webhook_secret, cfg, client, state, sse_tracker, idx in track_indices,
            )))

        # Wait until exact end of injection window to capture cutoff metrics
        cutoff_wait = (inj_start + cfg.duration_seconds) - time.monotonic()
        if cutoff_wait > 0:
            await asyncio.sleep(cutoff_wait)
        cutoff_snap = state.cutoff_snapshot()
        inj_duration = time.monotonic() - inj_start
        if cfg.audit_pg_container:
            perf_container = cfg.audit_pg_container.replace("-postgres", "-backend")
            s = sample_docker_stats(perf_container)
            if s:
                s["phase"] = "cutoff"
                resource_samples.append(s)

        # Wait for all intake tasks to complete
        await asyncio.gather(*intake_tasks, return_exceptions=True)

        # Special saturation hold/verify/release phase
        if cfg.profile == "saturation":
            max_slots = cfg.riders * cfg.capacity
            hold_deadline = time.monotonic() + 25.0
            while time.monotonic() < hold_deadline:
                async with state.lock:
                    assigned_now = sum(1 for o in state.orders.values() if o.assigned_rider_id is not None)
                if assigned_now >= max_slots:
                    break
                await asyncio.sleep(0.3)
            # Observe for 4s while saturated to confirm no overbooking occurs
            await asyncio.sleep(4.0)
            async with state.lock:
                held_active = sum(len(r.active_orders) for r in state.riders.values())
                held_peak = max((r.peak_occupancy for r in state.riders.values()), default=0)
                held_waiting = sum(1 for o in state.orders.values() if o.status == "READY" and o.assigned_rider_id is None)
            saturation_info = {
                "max_slots": max_slots,
                "active_assignments_while_held": held_active,
                "peak_occupancy_while_held": held_peak,
                "waiting_unassigned_while_held": held_waiting,
                "overbooked": held_peak > cfg.capacity or held_active > max_slots,
            }
            # Release all held orders via REAL PICKED_UP -> DELIVERED API calls
            state.hold_assignments = False
            release_tasks = []
            async with state.lock:
                for oid, rec in state.orders.items():
                    if rec.assigned_rider_id and rec.status == "READY":
                        r = state.riders[rec.assigned_rider_id]
                        release_tasks.append(asyncio.create_task(complete_order_delivery(oid, r, cfg, client, state)))
            await asyncio.gather(*release_tasks, return_exceptions=True)

        # 3. Drain period — keep riders online until all orders deliver or timeout expires
        drain_deadline = time.monotonic() + cfg.drain_timeout_seconds
        while time.monotonic() < drain_deadline:
            async with state.lock:
                delivered = sum(1 for o in state.orders.values() if o.status == "DELIVERED")
            if delivered >= cfg.orders:
                break
            await asyncio.sleep(0.5)

        final_snap = state.cutoff_snapshot()
        await sse_tracker.wait_all(timeout=10.0)

        # Spot-check reconnect-after-delivery hides live location
        for oid, rec in list(state.orders.items()):
            if rec.status == "DELIVERED" and oid in sse_tracker._tracked_order_ids:
                await sse_tracker.verify_reconnect(oid, rec.customer_token)
                if sse_tracker.stats.reconnect_checked >= 3:
                    break

        if cfg.audit_pg_container:
            perf_container = cfg.audit_pg_container.replace("-postgres", "-backend")
            s = sample_docker_stats(perf_container)
            if s:
                s["phase"] = "post_drain"
                resource_samples.append(s)
    finally:
        stop_riders.set()
        for t in rider_tasks:
            t.cancel()
        if rider_tasks:
            await asyncio.gather(*rider_tasks, return_exceptions=True)
        await sse_tracker.aclose()
        await client.aclose()

    total_duration = time.monotonic() - run_start
    client_invariants = evaluate_client_invariants(state, cfg.orders)
    order_ids = list(state.orders.keys())
    db_audit = run_sql_audit(cfg.audit_pg_container, cfg.audit_pg_user, cfg.audit_pg_db, order_ids, state.rider_ids_all)

    # Client-observed READY -> first offer discovery (includes poll delay!)
    discovery_ms = [
        (o.first_offer_seen_mono - o.ready_at_mono) * 1000.0
        for o in state.orders.values()
        if o.ready_at_mono is not None and o.first_offer_seen_mono is not None
    ]
    client_assign_ms = [
        (o.assigned_at_mono - o.ready_at_mono) * 1000.0
        for o in state.orders.values()
        if o.ready_at_mono is not None and o.assigned_at_mono is not None
    ]
    latencies = metrics.snapshot_latencies()
    latencies["scheduling_lag"] = summarize(state.scheduling_lags_ms)
    latencies["ready_to_offer_discovery_incl_poll"] = summarize(discovery_ms)
    latencies["ready_to_assign_client"] = summarize(client_assign_ms)

    riders_at_cap = sum(1 for r in state.riders.values() if r.peak_occupancy == r.capacity)
    peak_occ = max((r.peak_occupancy for r in state.riders.values()), default=0)

    sat_ok = True
    if saturation_info:
        sat_ok = (not saturation_info["overbooked"]) and saturation_info["active_assignments_while_held"] == saturation_info["max_slots"] and saturation_info["waiting_unassigned_while_held"] >= 1

    all_pass = (
        all(v == "PASS" for v in client_invariants.values())
        and db_audit.get("status") in ("PASS", "UNVERIFIED")
        and metrics.unexpected_http_errors == 0
        and metrics.network_errors == 0
        and sse_tracker.stats.unauthorized_deliveries == 0
        and sat_ok
    )

    report = {
        "run_id": cfg.run_id,
        "profile": cfg.profile,
        "overall_status": "PASS" if all_pass else "FAIL",
        "timestamp_utc": datetime.now(timezone.utc).isoformat(),
        "git_commit": git_commit_short(),
        "seed": cfg.seed,
        "config": {
            "base_url": cfg.base_url,
            "riders": cfg.riders,
            "restaurants": cfg.restaurants,
            "customers": cfg.customers,
            "orders": cfg.orders,
            "duration_seconds": cfg.duration_seconds,
            "capacity": cfg.capacity,
            "tracking_sample": cfg.tracking_sample,
            "drain_timeout_seconds": cfg.drain_timeout_seconds,
            "ping_interval_seconds": cfg.ping_interval_seconds,
        },
        "total_duration_s": round(total_duration, 2),
        "injection_duration_s": round(inj_duration, 2),
        "orders_per_second": round(len(state.orders) / max(0.001, inj_duration), 2),
        "http": {
            "total": metrics.total_http,
            "successful": metrics.successful_http,
            "rps": round(metrics.total_http / max(0.001, total_duration), 2),
            "unexpected_http_errors": metrics.unexpected_http_errors,
            "network_errors": metrics.network_errors,
            "timeouts": metrics.timeouts,
            "retries": metrics.retries,
            "error_samples": metrics.error_samples,
        },
        "cutoff": cutoff_snap,
        "final": final_snap,
        "latencies_ms": latencies,
        "rider_summary": {
            "client_peak_occupancy": peak_occ,
            "riders_reaching_capacity": riders_at_cap,
            "double_assignments": state.double_assignments,
            "capacity_violations": state.capacity_violations,
            "offer_accept_conflicts_409": state.offer_accept_conflicts,
            "accepted_offers": state.accepted_offers_count,
            "released_count": state.released_count,
        },
        "sse": sse_tracker.stats.to_dict(),
        "client_invariants": client_invariants,
        "db_audit": db_audit,
        "saturation": saturation_info if saturation_info else None,
        "resource_samples": resource_samples,
        "limitations": [
            "Travel/pickup/delivery durations are accelerated for turnover within the evaluation window; real 30s offer TTL and 60s offline threshold remain unchanged.",
            "Client offer discovery latency includes polling delay; authoritative DB ready_to_first_offer_ms and ready_to_assign_ms are reported under db_audit.",
            "Historical DB occupancy uses half-open intervals [assigned_at, released_at) and [offered_at, earliest_end); sub-ms transactional locking is proven by DispatchConcurrencyIT.",
            "SSE registry is single-instance in-process.",
        ],
    }
    return report, all_pass


def parse_args() -> SimulationConfig:
    p = argparse.ArgumentParser(description="Tomato Live async load & dispatch simulator")
    p.add_argument("--profile", choices=sorted(PROFILE_DEFAULTS.keys()), default="smoke")
    p.add_argument("--base-url", default="http://127.0.0.1:19090")
    p.add_argument("--allow-remote", action="store_true")
    p.add_argument("--riders", type=int)
    p.add_argument("--restaurants", type=int)
    p.add_argument("--customers", type=int)
    p.add_argument("--orders", type=int)
    p.add_argument("--duration", type=float)
    p.add_argument("--capacity", type=int)
    p.add_argument("--seed", type=int, default=42)
    p.add_argument("--tracking-sample", type=int)
    p.add_argument("--drain-timeout", type=float)
    p.add_argument("--output", default="artifacts/simulator")
    p.add_argument("--run-id", default=None)
    p.add_argument("--audit-pg-container", default="")
    p.add_argument("--audit-pg-user", default="tomato_perf")
    p.add_argument("--audit-pg-db", default="tomato_live_perf")
    args = p.parse_args()

    defaults = PROFILE_DEFAULTS[args.profile]
    base_url = validate_base_url(args.base_url, args.allow_remote)
    run_id = args.run_id or f"{datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ')}-{uuid.uuid4().hex[:6]}"
    return SimulationConfig(
        profile=args.profile,
        base_url=base_url,
        riders=args.riders if args.riders is not None else defaults["riders"],
        restaurants=args.restaurants if args.restaurants is not None else defaults["restaurants"],
        customers=args.customers if args.customers is not None else defaults["customers"],
        orders=args.orders if args.orders is not None else defaults["orders"],
        duration_seconds=args.duration if args.duration is not None else defaults["duration_seconds"],
        capacity=args.capacity if args.capacity is not None else defaults["capacity"],
        seed=args.seed,
        tracking_sample=args.tracking_sample if args.tracking_sample is not None else defaults["tracking_sample"],
        drain_timeout_seconds=args.drain_timeout if args.drain_timeout is not None else defaults["drain_timeout_seconds"],
        ping_interval_seconds=defaults["ping_interval_seconds"],
        offer_poll_interval_seconds=defaults["offer_poll_interval_seconds"],
        pickup_delay_seconds=defaults["pickup_delay_seconds"],
        delivery_delay_seconds=defaults["delivery_delay_seconds"],
        output_dir=args.output,
        run_id=run_id,
        allow_remote=args.allow_remote,
        audit_pg_container=args.audit_pg_container,
        audit_pg_user=args.audit_pg_user,
        audit_pg_db=args.audit_pg_db,
    )


def main() -> int:
    cfg = parse_args()
    webhook_secret = os.environ.get("PAYMENT_WEBHOOK_SECRET", "")
    if not webhook_secret:
        print("ERROR: PAYMENT_WEBHOOK_SECRET environment variable is required.", file=sys.stderr)
        return 2

    try:
        report, ok = asyncio.run(run_simulation(cfg, webhook_secret))
    except KeyboardInterrupt:
        print("Simulation cancelled by user.", file=sys.stderr)
        return 130
    except Exception as exc:
        print(f"Simulation failed: {type(exc).__name__}: {exc}", file=sys.stderr)
        return 1

    json_path, md_path = write_reports(report, cfg.output_dir, cfg.profile, cfg.run_id)
    print(f"PROFILE={cfg.profile} RUN_ID={cfg.run_id} STATUS={report['overall_status']}")
    print(f"ORDERS created={report['final']['orders_created']}/{cfg.orders} delivered={report['final']['orders_delivered']}/{cfg.orders} cutoff_delivered={report['cutoff']['orders_delivered']} cutoff_assigned={report['cutoff']['orders_assigned']}")
    print(f"INVARIANTS client={report['client_invariants']} db_audit={report['db_audit'].get('status')}")
    print(f"REPORTS json={json_path} md={md_path}")
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
