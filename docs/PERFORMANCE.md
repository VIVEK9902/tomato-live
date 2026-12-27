# Tomato Live — Performance & Dispatch Verification Summary (Phase 11)

All measurements below were collected on **2026-12-27** against the isolated disposable `tomato-live-perf` stack (`docker-compose.perf.yml`, `tomato-live:local` built from `0ffe618`, PostgreSQL `16.8-alpine`, Redis `7.4.2-alpine`, `DB_POOL_MAX_SIZE=10`, `DISPATCH_POLL_INTERVAL_MS=250`, `DISPATCH_BATCH_SIZE=10`, `DISPATCH_WORKER_THREADS=4`, `OFFER_TTL_SECONDS=30`, `RIDER_OFFLINE_SECONDS=60`, `AI_ENABLED=false`) on Windows Docker Desktop. No development data or Groq quota was touched.

## Simulation Flow

```mermaid
flowchart LR
    SIM["scripts/simulate.py\n(asyncio + httpx)"] --> EVAL["POST /api/eval/actors"]
    SIM --> ORD["Monotonic Order Intake\ncreate -> HMAC pay -> ACCEPT -> READY"]
    SIM --> RDR["100 Moving Rider Loops\n5s GEO pings + offer poll/accept -> PICKED_UP -> DELIVERED"]
    SIM --> SSE["Dedicated SSE Pool\nGET /api/orders/{id}/track"]
    ORD --> API["Spring Boot API\n(tomato-live-perf)"]
    RDR --> API
    SSE --> API
    API --> PG[("PostgreSQL 16.8\norders + dispatch_jobs + offers + assignments")]
    API --> RD[("Redis 7.4.2\nGEO + 60s Freshness")]
    API --> SQL["scripts/sql/verify-dispatch-invariants.sql\n(read-only DB audit)"]
```

## Profile Comparison (Actual Measured Results)

| Metric | Smoke (`smoke-p11`) | Saturation (`sat-clean`) | Standard / G2 (`std-p11`) | Evaluation (`eval-p11`) |
|---|---:|---:|---:|---:|
| Status | **PASS** | **PASS** | **PASS** | **PASS** |
| Riders / Restaurants / Customers | `5 / 2 / 10` | `5 / 2 / 12` | `100 / 10 / 200` | `100 / 10 / 300` |
| Rider Capacity | `2` | `2` | `2` | `2` |
| Target Orders / Window | `10 / 5s` | `12 / 3s` (held) | `200 / 60s` | `300 / 120s` |
| Actual Injection Duration | `5.0s` | `3.0s` | `60.01s` | `120.02s` |
| Total Run Duration | `40.66s` | `16.57s` | `72.05s` | `133.32s` |
| Orders Created / Paid / READY (cutoff) | `10 / 10 / 10` | `12 / 12 / 12` | `200 / 199 / 199` | `299 / 299 / 298` |
| Orders Assigned / Delivered (cutoff) | `8 / 7` | `10 / 0` (held) | `194 / 180` | `295 / 287` |
| Orders Remaining (cutoff) | `3` | `12` | `20` | `12` |
| Final Delivered (post-drain) | **`10 / 10`** | **`12 / 12`** | **`200 / 200`** | **`300 / 300`** |
| Total HTTP Requests (`req/s`) | `470` (`11.56`) | `191` (`11.53`) | `8,689` (`120.60`) | `18,841` (`141.32`) |
| Unexpected HTTP / Net / Timeouts / Retries | `0 / 0 / 0 / 0` | `0 / 0 / 0 / 0` | `0 / 0 / 0 / 0` | `0 / 0 / 0 / 0` |
| Order Create Latency `p50 / p95 / max` (ms) | `30.4 / 36.4 / 36.4` | `31.3 / 138.3 / 138.3` | `206.3 / 936.2 / 1282.5` | `60.7 / 554.9 / 2589.1` |
| Location Ping Latency `p50 / p95 / max` (ms) | `18.5 / 27.2 / 34.1` | `27.9 / 65.5 / 65.5` | `216.7 / 902.8 / 2973.5` | `51.7 / 588.6 / 4600.1` |
| Offer Accept Latency `p50 / p95 / max` (ms) | `44.8 / 88.1 / 88.1` | `45.6 / 117.0 / 117.0` | `195.5 / 832.4 / 1328.3` | `50.6 / 499.2 / 2542.0` |
| DB `ready_to_first_offer_ms` `p50 / p95 / p99 / max` | `256.1 / 286.9 / 292.3 / 293.7` | `255.0 / 8478.4 / 8806.5 / 8888.6` | `161.7 / 287.0 / 299.6 / 310.1` | `157.0 / 276.6 / 298.5 / 473.1` |
| DB `ready_to_assign_ms` `p50 / p95 / p99 / max` | `649.9 / 30579.3 / 30602.3 / 30608.1` | `571.4 / 8738.3 / 9023.4 / 9094.7` | `979.5 / 1964.8 / 2423.8 / 3696.9` | `665.1 / 1467.8 / 2485.4 / 3868.7` |
| Client Peak Occupancy / Riders at Cap | `2 / 2` (`DB: 3`) | `2 / 5` (`DB: 5`) | `2 / 47` (`DB: 48`) | `2 / 53` (`DB: 57`) |
| Offers Expired / Reassigned | `2 / 2` *(note 1)* | `0 / 0` | `0 / 0` | `0 / 0` |
| Double Assignments / Capacity Violations | **`0 / 0`** | **`0 / 0`** | **`0 / 0`** | **`0 / 0`** |
| DB Invariant Audit | **PASS** | **PASS** | **PASS** | **PASS** |
| SSE Connected / Peak Concurrent / Events | `2 / 2 / 12` | `2 / 2 / 15` | `20 / 16 / 135` | `20 / 14 / 134` |
| SSE Snapshot `p50 / p95` (ms) | `27.9 / 30.0` | `19.0 / 77.8` | `83.6 / 148.2` | `59.5 / 148.9` |
| SSE Disconnects / Unauth / Reconnects | `0 / 0 / 2/2` | `0 / 0 / 2/2` | `0 / 0 / 3/3` | `0 / 0 / 3/3` |
| Backend RAM (cutoff / post-drain) | `377.8 / 383.2 MiB` | `368.2 / 371.2 MiB` | `421.5 / 421.7 MiB` | `418.0 / 418.0 MiB` |

*(Note 1: `smoke-p11` ran right after `check_contracts.py` without resetting the disposable perf stack, so 1 rider left online from the contract check intercepted 2 offers, demonstrating real 30s expiry + reassignment with `db_audit=PASS`. Subsequent profiles each started from a fresh disposable `tomato-live-perf` stack.)*

## Capacity Saturation & Recovery (`sat-clean`)
- `5` eligible riders × capacity `2` = `10` max slots; `12` orders injected and held prior to pickup.
- Observed while held: `active_assignments_while_held = 10`, `peak_occupancy_while_held = 2`, `waiting_unassigned_while_held = 2`, `overbooked = false`.
- After releasing via real `PICKED_UP → DELIVERED` API transitions, both waiting orders were dispatched automatically and all `12/12` orders completed with `0` errors and `db_audit = PASS`.

## Running the Simulator Locally (Windows PowerShell)
```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r scripts/requirements-simulator.txt
.\.venv\Scripts\python.exe scripts/test_simulator.py -v

# Start isolated disposable perf stack with ephemeral secrets
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$jwt = New-Object byte[] 32; $rng.GetBytes($jwt)
$wh = New-Object byte[] 24; $rng.GetBytes($wh)
$db = New-Object byte[] 16; $rng.GetBytes($db)
$env:PERF_JWT_SECRET = [Convert]::ToBase64String($jwt)
$env:PERF_WEBHOOK_SECRET = ([BitConverter]::ToString($wh) -replace "-", "").ToLower()
$env:PERF_DB_PASSWORD = ([BitConverter]::ToString($db) -replace "-", "").ToLower()
$env:PAYMENT_WEBHOOK_SECRET = $env:PERF_WEBHOOK_SECRET
docker compose -f docker-compose.perf.yml up -d

# Run profiles (always use fresh disposable stack between profiles)
.\.venv\Scripts\python.exe scripts/simulate.py --profile smoke --base-url http://127.0.0.1:19090 --audit-pg-container tomato-live-perf-postgres
.\.venv\Scripts\python.exe scripts/simulate.py --profile saturation --base-url http://127.0.0.1:19090 --audit-pg-container tomato-live-perf-postgres
.\.venv\Scripts\python.exe scripts/simulate.py --profile standard --base-url http://127.0.0.1:19090 --audit-pg-container tomato-live-perf-postgres
.\.venv\Scripts\python.exe scripts/simulate.py --profile evaluation --base-url http://127.0.0.1:19090 --audit-pg-container tomato-live-perf-postgres

# Tear down disposable perf stack (never affects the dev stack)
docker compose -f docker-compose.perf.yml down -v
```

## Limitations
- **Accelerated turnover:** Simulated travel/pickup/delivery pauses (`0.3s–2.5s`) accelerate completion inside 60s/120s windows; real `30s` offer expiry and `60s` rider offline thresholds remain unchanged.
- **Polling discovery vs DB dispatch:** Client `ready_to_offer_discovery_incl_poll` includes offer polling delay (`0.4s–0.75s`); authoritative DB `ready_to_first_offer_ms` (`p95=276.6ms` at 300 orders) reflects pure PostgreSQL queue + Redis GEO performance.
- **SSE concurrency:** Because individual orders complete within ~4–5s in the accelerated turnover profile, `peak_concurrent` was `16` (`standard`) and `14` (`evaluation`) out of `20` subscribed orders. Sustained `24/24` concurrent streams alive past `120s` was separately verified in Phase 09.
- **Historical DB occupancy reconstruction:** Uses half-open intervals `[assigned_at, released_at)` and `[offered_at, earliest_end)` with releases ordered before acquisitions at equal timestamps; sub-millisecond transactional locking is proven by `DispatchConcurrencyIT` (15 races).
- **Single-instance SSE:** In-process subscription registry; multi-replica scaling requires cross-instance fan-out.
