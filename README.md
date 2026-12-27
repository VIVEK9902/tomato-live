# Tomato Live

Production-style food delivery dispatch and live tracking backend built with Java 21, Spring Boot 3.5.16, PostgreSQL 16, Redis 7, Flyway, and OpenAPI.

## Feature Status

| Requirement | Description | Local | Live |
|---|---|---|---|
| Phase 01 | Spring Boot foundation, Postgres, Redis, Flyway, `/actuator/health`, Swagger UI `/docs` | Verified (2 unit + 5 Testcontainers ITs, live HTTP + restart check) | Public repo verified; live host pending |
| Phase 02 | Multi-stage `Dockerfile`, full-stack Compose, GitHub Actions CI, Railway guide | Verified (`2` unit + `5` ITs, `389MB` non-root image, HTTP/restart/PORT `9091` checks) | CI green ([run 51973434305](https://github.com/VIVEK9902/tomato-live/actions/runs/51973434305)); Railway provisioning pending (see `docs/DEPLOYMENT.md`) |
| M1 | JWT authentication, roles, validation, error envelope & `POST /api/eval/actors` (`V2`) | Verified locally + CI ([run 51987706532](https://github.com/VIVEK9902/tomato-live/actions/runs/51987706532)) | Pending Railway deployment |
| M2 | Order state machine & idempotent creation (`V3`, `POST/GET /api/orders`) | Verified locally + CI ([run 52062642690](https://github.com/VIVEK9902/tomato-live/actions/runs/52062642690)) | Pending Railway deployment |
| M3 | Rider locations (Redis GEO) & 60s offline detection (`POST /api/riders/{id}/location`) | Verified locally + CI ([run 52065162729](https://github.com/VIVEK9902/tomato-live/actions/runs/52065162729)) | Pending Railway deployment |
| M4 | Asynchronous dispatch (`V5`), 30s timed offers & concurrent offer acceptance | Verified locally + CI ([run 52079972769](https://github.com/VIVEK9902/tomato-live/actions/runs/52079972769)) | Pending Railway deployment |
| M5 | Live tracking (SSE) & dynamic ETA (`GET /api/orders/{id}/track`) | Verified locally + CI ([run 52087848144](https://github.com/VIVEK9902/tomato-live/actions/runs/52087848144)) | Pending Railway deployment |
| M6 | Signed & idempotent payment webhooks (`V4`, `POST /api/payments/webhook`) | Verified locally + CI ([run 52062642690](https://github.com/VIVEK9902/tomato-live/actions/runs/52062642690)) | Pending Railway deployment |
| M7 | Grounded AI support (`POST /api/support/ask`, Groq `openai/gpt-oss-20b`) & delay classification (`GET /api/admin/delays`) | Verified locally + CI ([run 52091582081](https://github.com/VIVEK9902/tomato-live/actions/runs/52091582081)) | Pending Railway deployment |
| G1 | Integration tests for dispatch races (`DispatchConcurrencyIT` + `DispatchIT` + `OrderIT` + `PaymentWebhookIT`) | Verified locally (`41` unit + `58` ITs = `99/99`, 15 dispatch races) | Pending CI run |
| G2 | Simulator with 200 orders and 100 moving riders (`scripts/simulate.py`) + 300-order/120s evaluation profile | Verified locally (`smoke`, `saturation`, `standard` 200/200, `evaluation` 300/300, `db_audit=PASS`, `0` errors; see [docs/PERFORMANCE.md](docs/PERFORMANCE.md)) | Pending CI run |
| Engineering | Automated testing, containerization, CI, deployment guide & documentation | Verified locally + CI (through Phase 10); Railway deployment pending | Pending Railway deployment |
| Bonus | Two-order route batching / Surge-aware assignment / Rate limiting | Support-specific Redis rate limiting implemented in Phase 10 (`SUPPORT_REQUESTS_PER_MINUTE`); route batching and surge assignment **not implemented** | Pending |
| Phase 12A | React + TypeScript frontend initialization (`frontend/`, Vite) | Verified locally (`oxlint`, `vite build`, dev `200`) | CI passed ([run 52128435778](https://github.com/VIVEK9902/tomato-live/actions/runs/52128435778)) |
| Phase 12B | Owner's manual Tailwind CSS v4 setup (`@tailwindcss/vite`, `@import "tailwindcss";`) | Verified (`oxlint`, local `tsc -b && vite build`, emitted CSS utilities/media rule); live browser check **unverified** (no `chrome_devtools` MCP) | CI passed ([run 52133062663](https://github.com/VIVEK9902/tomato-live/actions/runs/52133062663)) |
| Phase 12C | Backend `CORS_ALLOWED_ORIGINS` + full React delivery demo (Home, Customer SSE/map/payment/support, Restaurant, Rider, Admin) + `frontend` unit tests + Vercel SPA config | Verified (`45` unit + `62` IT = `107/107` Java, `5/5` Python, `10/10` frontend, `oxlint` `0/0`, `tsc -b && vite build`, `14/14` live cross-origin API/SSE checks) | CI passed ([run 52137867053](https://github.com/VIVEK9902/tomato-live/actions/runs/52137867053)) |
| Phase 13A | Map teardown fix (`animate: false`), explicit `--base-url` payment command, CSS dedup, prod `VITE_API_BASE_URL` guard, cancellable `/actuator/health` wake check, Playwright browser & docs | Verified (`oxlint` `0/0`, `13/13` frontend tests, 3 origin builds, Playwright Chromium E2E across `390`/`768`/`1440` px incl. tile-abort teardown, ETA `12 min (668s) → 11 min (629s)`, `0` page errors) | Pending CI run |

## Deployment Placeholders
- **Public API Base URL:** `TBD (Phase 02)`
- **Swagger UI:** `TBD (Phase 02) /docs`
- **Public GitHub Repo:** `https://github.com/VIVEK9902/tomato-live`

## Local Setup & Quickstart (Windows PowerShell)

### Prerequisites
- Java 21 (`javac -version`)
- Docker Desktop (with Docker Compose v2)
- Git

### 1. Configure environment
Copy `.env.example` to `.env` (never commit `.env`) and replace placeholder passwords with random local-only values.

### 2. Choose your local run workflow

**Workflow A — Dependencies in Docker, Spring Boot on Windows host (fast iteration):**
```powershell
docker compose config --quiet
docker compose up -d
docker compose ps
.\scripts\start-local.ps1
```

**Workflow B — Full stack (PostgreSQL, Redis, and backend) in Docker Compose:**
```powershell
docker compose --profile app up -d --build
docker compose --profile app ps
```

*(Both workflows publish the API on `PORT`, default `9090`. Stop Workflow A before starting Workflow B so they do not compete for port `9090`.)*

Default host ports avoid common collisions:
- **PostgreSQL:** `127.0.0.1:5433` (container `5432`)
- **Redis:** `127.0.0.1:6380` (container `6379`)
- **API:** `http://127.0.0.1:9090`

To test dynamic `PORT` binding in Workflow B:
```powershell
$env:PORT = "9091"
$env:CONTAINER_PORT = "9091"
docker compose --profile app up -d
```

### 3. Run unit and integration tests
```powershell
Push-Location backend
.\mvnw.cmd -B clean verify
Pop-Location
```

Or on Linux/macOS:
```bash
cd backend
./mvnw -B clean verify
```

### 4. CI, Simulator & Cloud Deployment
- **Frontend (Phases 12A–12C):** React `19.3.1` + TypeScript `~7.1.2` + Vite `8.4.6` + Tailwind CSS v4 (`tailwindcss@^4.3.5`, `@tailwindcss/vite@^4.3.5`, manually configured by Vivek Kumar) under `frontend/`. Includes actor-isolated routes `/`, `/customer`, `/restaurant`, `/rider`, and `/admin` (separate verified `ADMIN` token), in-memory JWT storage only (refresh clears sessions), single-click synthetic demo provisioning (`POST /api/eval/actors` for 1 customer, 1 restaurant, 1 rider cap 2 near `16.5062, 80.6480`), explicit demo rider ping loop (`~5s`, persists across dashboard switches, clearly labeled simulated straight-line route), idempotent order creation with paired `Idempotency-Key`, copyable local signed payment command (`scripts/send-payment.py` — never signs in the browser), `fetch`-based authenticated SSE tracking (`GET /api/orders/{id}/track`) with chunked parser and monotonic/terminal handling, React Leaflet map with coordinate text fallback, explicit-submit AI support (`POST /api/support/ask`), and admin delay evidence (`GET /api/admin/delays` + Recharts when active orders exist). Vercel SPA config is at `frontend/vercel.json`. Cloud deployment is **not** executed yet.
  - **Signed payment command (local & hosted):** The Customer page builds `python scripts/send-payment.py --base-url <API_ORIGIN> --order-id <UUID> --amount <amount>` using the validated build-time `VITE_API_BASE_URL` origin (never signs in the browser, never embeds secrets). Run it at the **repository root** with `PAYMENT_WEBHOOK_SECRET` exported in your shell environment (a root `.env` file alone is not loaded by Python).
    - Local example (PowerShell):
      ```powershell
      # Load your local ignored secret into this shell only (do not print it), then:
      python scripts/send-payment.py --base-url http://localhost:9090 --order-id <ORDER_UUID> --amount 250.00
      ```
    - Hosted example (PowerShell):
      ```powershell
      python scripts/send-payment.py --base-url https://<your-backend-origin> --order-id <ORDER_UUID> --amount 250.00
      ```
    - Successful payment updates `payment_status` to `PAID` while order `status` stays `PLACED` until restaurant acceptance.
  ```powershell
  Push-Location frontend
  npm ci
  npm run dev     # http://localhost:5173 (targets backend http://localhost:9090)
  npm run lint    # oxlint
  npm test        # tsc -p tsconfig.test.json && node --test
  npm run build   # tsc -b && vite build
  Pop-Location
  ```
- **Load simulator & invariant audit (Phase 11):** Reusable async Python simulator under `scripts/simulate.py` (`smoke`, `saturation`, `standard` 200 orders/100 riders, `evaluation` 300 orders/100 riders/120s), isolated perf stack (`docker-compose.perf.yml`), read-only SQL audit (`scripts/sql/verify-dispatch-invariants.sql`), and API contract regression (`scripts/check_contracts.py`). See [docs/PERFORMANCE.md](docs/PERFORMANCE.md) for setup, commands, and actual measured results.
- **GitHub Actions CI:** `.github/workflows/ci.yml` runs `./mvnw -B clean verify`, builds `tomato-live:ci`, runs simulator unit tests, API contract regression, and an isolated `smoke` simulation with SQL invariant audit.
- **Railway deployment guide:** See [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) for service wiring, `jdbc:postgresql://` mapping, private networking, health-check setup, and January 2027 availability notes.

### 5. Local URLs
- Root info: `http://127.0.0.1:9090/`
- Health check (no details exposed): `http://127.0.0.1:9090/actuator/health`
- Swagger UI: `http://127.0.0.1:9090/docs`
- OpenAPI JSON: `http://127.0.0.1:9090/v3/api-docs`

## Configuration Reference

| Variable | Default | Purpose |
|---|---|---|
| `PORT` | `9090` | HTTP server port (and host port in Workflow B) |
| `CONTAINER_PORT` | `9090` | Container listening port in Workflow B |
| `SPRING_PROFILES_ACTIVE` | `default` | Active Spring profile |
| `POSTGRES_DB` | `tomato_live` | PostgreSQL database name |
| `POSTGRES_USER` | `tomato` | PostgreSQL user |
| `POSTGRES_PASSWORD` | required (no fallback in Compose) | PostgreSQL password |
| `POSTGRES_HOST_PORT` | `5433` | Host loopback port mapped to Postgres `5432` |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://127.0.0.1:5433/tomato_live` | JDBC connection URL (`postgres:5432` inside Compose) |
| `DB_POOL_MAX_SIZE` / `DB_POOL_MIN_IDLE` | `10` / `2` | HikariCP pool sizing for small cloud tiers |
| `REDIS_HOST_PORT` | `6380` | Host loopback port mapped to Redis `6379` |
| `REDIS_URL` | `redis://127.0.0.1:6380` | Redis URL (`redis://redis:6379` in Compose; supports `rediss://` TLS) |
| `EVAL_ENABLED` | `false` | Enables `POST /api/eval/actors` (`404` when `false`; set `true` in evaluation deployments) |
| `EVAL_MAX_RIDERS` / `EVAL_MAX_RESTAURANTS` / `EVAL_MAX_CUSTOMERS` | `500` / `100` / `1000` | Per-category provisioning caps for `POST /api/eval/actors` |
| `EVAL_MAX_TOTAL_ACTORS` / `EVAL_MAX_RIDER_CAPACITY` | `1500` / `50` | Total batch and rider capacity caps |
| `JWT_SECRET` | required (no default) | Standard Base64 encoding of ≥32 random bytes (HS256); generate with `openssl rand -base64 32` |
| `JWT_ISSUER` / `JWT_AUDIENCE` | `tomato-live` / `tomato-live-api` | JWT claims validated on every protected request |
| `JWT_TTL_SECONDS` | `86400` | Default token lifetime in seconds (24h) |
| `CORS_ALLOWED_ORIGINS` | empty (Compose default `http://localhost:5173`) | Exact comma-separated `http`/`https` browser origins (no wildcards, no cookie credentials) |
| `PAYMENT_WEBHOOK_SECRET` | empty | Private HMAC secret for payment webhooks (Phase 05+) |
| `PAYMENT_WEBHOOK_TOLERANCE_SECONDS` | `300` | Webhook timestamp skew tolerance (Phase 05+) |
| `DISPATCH_SEARCH_RADIUS_KM` | `5.0` | Rider GEO search radius default (km) |
| `RIDER_OFFLINE_SECONDS` | `60` | Rider freshness cutoff in seconds (`>= 60s` offline) |
| `RIDER_CLEANUP_INTERVAL_MS` / `RIDER_CLEANUP_BATCH_SIZE` | `10000` / `200` | Bounded stale GEO cleanup sweep interval (ms) and batch size |
| `RIDER_SNAPSHOT_TTL_SECONDS` / `RIDER_CLEANUP_ENABLED` | `180` / `true` | Per-rider hash snapshot TTL (s) and cleanup toggle |
| `OFFER_TTL_SECONDS` | `30` | Dispatch offer lifetime in seconds (Phase 07+) |
| `SSE_ASYNC_TIMEOUT_MS` | `1800000` | Max SSE stream lifetime in ms (30 min; bounded by remaining JWT lifetime) |
| `SSE_HEARTBEAT_INTERVAL_MS` / `SSE_RECONCILE_INTERVAL_MS` | `15000` / `10000` | SSE `: heartbeat` comment interval and offline/JWT/deactivation sweep (ms) |
| `SSE_MAX_SUBSCRIBERS_TOTAL` / `SSE_MAX_SUBSCRIBERS_PER_ORDER` | `1000` / `10` | Bounded SSE registry limits (`503` / `429` when exceeded) |
| `SSE_DELIVERY_THREADS` / `SSE_DELIVERY_QUEUE_CAPACITY` | `4` / `256` | Bounded outbound SSE delivery executor |
| `ETA_AVERAGE_SPEED_KMPH` / `ETA_ROAD_DISTANCE_FACTOR` / `ETA_PICKUP_HANDLING_SECONDS` | `25.0` / `1.25` / `90` | Shared Haversine ETA model parameters |
| `AI_ENABLED` / `AI_PROVIDER` / `AI_MODEL` | `false` / `groq` / `openai/gpt-oss-20b` | Enables Groq native function calling (`FALLBACK` when `false` or key missing) |
| `AI_BASE_URL` / `GROQ_API_KEY` | `https://api.groq.com/openai/v1` / empty | OpenAI-compatible Groq endpoint and private API key (never committed or logged) |
| `AI_CONNECT_TIMEOUT_MS` / `AI_READ_TIMEOUT_MS` / `AI_MAX_COMPLETION_TOKENS` | `3000` / `10000` / `512` | Bounded provider HTTP timeouts and token cap |
| `AI_MAX_PROVIDER_CALLS_PER_QUESTION` / `AI_FALLBACK_ENABLED` | `2` / `true` | Per-question provider call ceiling and deterministic fallback toggle |
| `AI_PROVIDER_MAX_REQUESTS_PER_MINUTE` / `AI_PROVIDER_DAILY_BUDGET` / `SUPPORT_REQUESTS_PER_MINUTE` | `8` / `80` / `10` | Redis fixed-window quota & per-customer rate limits (daily resets `00:00 UTC`) |
| `PAYMENT_WAIT_THRESHOLD_SECONDS` / `RESTAURANT_ACCEPTANCE_THRESHOLD_SECONDS` | `300` / `180` | Delay SLA assumptions (s) — application defaults, not official spec |
| `PREPARATION_THRESHOLD_SECONDS` / `DISPATCH_DELAY_THRESHOLD_SECONDS` | `1200` / `120` | Delay SLA assumptions (s) |
| `PICKUP_DELAY_THRESHOLD_SECONDS` / `IN_TRANSIT_DELAY_THRESHOLD_SECONDS` | `600` / `1800` | Delay SLA assumptions (s) |
| `DELAY_ADMIN_MAX_SCAN_LIMIT` | `500` | Bounded active-order scan ceiling for `GET /api/admin/delays` |

## Test Access Plan & Authentication (Phase 03)
- **Disposable evaluation actors (`POST /api/eval/actors`):** Public when `EVAL_ENABLED=true` (returns `404` when `false`). Never issues `ADMIN` actors. Seeds initial rider positions into Redis GEO strictly after PostgreSQL commit (`503 LOCATION_STORE_UNAVAILABLE` if Redis fails).
  ```powershell
  $body = '{"riders":2,"restaurants":1,"customers":1,"near":{"lat":16.5062,"lng":80.6480},"rider_capacity":2}'
  curl.exe -s -X POST -H "Content-Type: application/json" -d $body "http://127.0.0.1:9090/api/eval/actors"
  ```
- **Rider location ping (`POST /api/riders/{id}/location`, Phase 06):** Requires matching `RIDER` JWT (other riders/customers/restaurants/admins get `403 RIDER_ACCESS_DENIED`). Validates Web Mercator bounds (`lat ∈ [-85.05112878, 85.05112878]`, `lng ∈ [-180, 180]`), stores atomically via Redis `TIME` (`tomato:riders:geo`, `tomato:riders:last_seen`, `tomato:rider:{id}:location`), and treats riders silent `>= 60s` as offline. Auth still performs 1 PK `SELECT` on `actors` (`is_active`); no SQL writes run on pings.
  ```powershell
  curl.exe -s -X POST -H "Authorization: Bearer <RIDER_JWT>" -H "Content-Type: application/json" `
    -d '{"lat":16.5062,"lng":80.6480}' "http://127.0.0.1:9090/api/riders/<RIDER_ID>/location"
  ```
- **Measured Phase 06 local workload (Docker Desktop Windows, 2026-12-27):** `100` moving riders × `6` rounds at 5s cadence (`25.42s` elapsed, `20` worker threads): **`600/600` HTTP `200`**, `avg=63.58ms`, `p50=59.04ms`, `p95=110.50ms`, `max=141.27ms`, `geo_cardinality=100`, `fresh_online=100`, live stale sweep removed aged rider and fresh ping restored it (`200`).
- **Swagger UI walkthrough:** Open `/docs` → expand `POST /api/eval/actors` → **Try it out** → execute → copy a returned `token` → click **Authorize** → paste token (without `Bearer `) → call `GET /api/auth/me`.
- **Operator-only `ADMIN` provisioning (no HTTP endpoint):**
  ```powershell
  java -Dspring.main.web-application-type=none -jar backend\target\tomato-live-0.1.0-SNAPSHOT.jar `
    --spring.profiles.active=admin-provision `
    --admin.display-name=Operator-Admin `
    --admin.token-ttl-seconds=3600
  ```
  Run only in a trusted environment with `SPRING_DATASOURCE_URL`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, and `JWT_SECRET` configured. Never commit issued tokens or secrets.

- **Payment webhook simulation (`scripts/send-payment.py`, Phase 05):** Python 3 stdlib script that signs exact UTF-8 JSON bytes from `PAYMENT_WEBHOOK_SECRET` in the environment (never passed as CLI arg, never printed). Defaults to `http://127.0.0.1:9090`.
  ```powershell
  # Load your local ignored secret into the current shell session without printing it, then:
  python scripts/send-payment.py --order-id <ORDER_UUID> --amount 250.00
  # Replay test with the same event ID (expect HTTP 409 PAYMENT_REPLAY):
  python scripts/send-payment.py --order-id <ORDER_UUID> --amount 250.00 --event-id <EVT_ID>
  ```
- **Explicit replay & cancellation assumptions:** Duplicate `provider_event_id` returns `409 PAYMENT_REPLAY` (even with a fresh timestamp or on a different order); a different event ID for an already-paid order returns `409 ALREADY_PAID`. Customers may cancel `PLACED`/`ACCEPTED`; owning restaurant or admin may cancel before `PICKED_UP`. Automated refunds after payment-then-cancel are out of scope. Real commerce deployments must compute order totals server-side from a catalog instead of trusting client totals.

## AI Usage Log
- **Phase 01:** Used Antigravity (Gemini Helium, high effort) to inspect the workspace, scaffold `backend/` (Spring Boot 3.5.16, Flyway baseline, stateless security, OpenAPI `/docs`, `InfrastructureHealthIndicator`, unit + Testcontainers tests), `docker-compose.yml`, `.env.example`, `.gitignore`, `.gitattributes`, `scripts/start-local.ps1` (switched to relative `java -jar` launch to handle Unicode ancestor paths), and initial documentation. Executed Docker Compose health checks, `.\mvnw.cmd -B clean verify` (2 unit + 5 integration tests passed), live HTTP checks (`/`, `/actuator/health`, `/docs`, `/v3/api-docs`, anonymous `401`), and restart/Flyway repeatability verification. Pushed as `5c3cd91aafd131bc6a1275e161540c635d61ae5c`. Human review completed by Vivek Kumar.
- **Phase 02:** Used Antigravity (Gemini Helium, high effort) to create and review the multi-stage `Dockerfile`, `.dockerignore`, full-stack `docker-compose.yml` (`app` profile preserving existing project name/volume/network), cloud-ready `application.yml` and `.env.example`, `.github/workflows/ci.yml`, `docs/DEPLOYMENT.md`, and updated docs. Fixed Compose defects discovered during review (aligned `default` network key with existing `tomato-live_default` label, added `stop_grace_period: 25s`, passed through `SSE_ASYNC_TIMEOUT_MS`, bound backend host port to `127.0.0.1`, switched health check to runtime `$${PORT}`). Verified `docker compose config --quiet`, `.\mvnw.cmd -B clean verify` (2 unit + 5 Testcontainers ITs passed), `docker build` (`389MB`, non-root `tomato` UID `100`, no `.env`/secrets in image), startup (`6.701s`), internal Postgres/Redis connectivity, `/`, `/actuator/health`, `/docs` (relative `302` + HSTS under `X-Forwarded-Proto: https`), `/v3/api-docs` (`servers[0].url` = `https://tomato-live.up.railway.app` with forwarded headers), anonymous `401` JSON envelope, graceful shutdown (`ExitCode 143`) + restart with Flyway persistence (`1` row), and dynamic `PORT=9091`. Pushed as `50a2ca010cc8ac16bfa904e3f8207a7cccea1b9e`; GitHub Actions CI passed ([run 51973434305](https://github.com/VIVEK9902/tomato-live/actions/runs/51973434305)). Railway cloud provisioning remains pending owner authentication.
- **Phase 03:** Used Antigravity (Gemini Helium, high effort) to implement `V2__create_actors_and_profiles.sql` (composite `(actor_id, role)` foreign keys), HS256 JWT issuance/validation (`JwtConfig`, `JwtProperties`, `JwtTokenService`, `ActorJwtValidator`, `JwtRoleAuthenticationConverter`, `CurrentActor`), extended `SecurityConfig` (`@EnableMethodSecurity`, `ASYNC`/`ERROR` dispatcher permitAll), `RequestIdFilter`, `GlobalExceptionHandler`, `GeoValidation`, `POST /api/eval/actors` (flag-gated, transactional batch insert, exact contract, no `ADMIN`), `GET /api/auth/me`, `AdminProvisioningRunner` (`@Profile("admin-provision")`), OpenAPI docs, and CI action upgrades (`checkout@v7`, `setup-java@v6`, `upload-artifact@v7`). Fixed two real defects surfaced by tests (explicit raw `SignedJWT` check requiring `iat` and `exp` since Spring's `NimbusJwtDecoder` synthesizes `iat`, and `@Autowired` on `JwtTokenService`'s primary constructor). Verified `.\mvnw.cmd -B clean verify` (`11` unit + `13` Testcontainers ITs passed; 410-actor batch provisioned in `687 ms`), Docker rebuild (`389MB`), `EVAL_ENABLED=false` (`404`), `EVAL_ENABLED=true` (`200`), all role `/api/auth/me` + `401` checks, restart token validity, and Flyway `V1` + `V2`. Pushed as `118212f73aee5ebc76b475b8232ae0c05dacbd80`; CI passed with zero warnings ([run 51987706532](https://github.com/VIVEK9902/tomato-live/actions/runs/51987706532)).
- **Phase 04:** Used Antigravity (Gemini Helium, XHigh effort) to implement `V3__create_orders_and_history.sql`, `com.tomato.live.order.*` (`OrderController`, `OrderService`, `OrderRepository`, `OrderStateMachine`, `OrderAuthorizationService`, DTOs), `Hashing`, and `ActorRepository` coordinate lookups. Implemented PostgreSQL `ON CONFLICT DO NOTHING` idempotency with canonical SHA-256 request hashing (normalizing decimals and omitting dynamic DB defaults), `SELECT ... FOR UPDATE` transition locking, declarative `CHECK` constraints, role-scoped SQL pagination, and `OrderStateMachineTest` + `OrderIT` (incl. 20-thread simultaneous create and cancel-vs-accept race). Verified `.\mvnw.cmd -B clean verify` (`16` unit + `18` Testcontainers ITs passed). Pushed as `1deda9a80defb4f07534825d1bbb493d24fd9707`; Phase 04 CI ([run 52061145195](https://github.com/VIVEK9902/tomato-live/actions/runs/52061145195)) failed due to `DELETE FROM actors` FK ordering on Linux when `OrderIT` ran before `EvalAndAuthIT` — fixed in Phase 05.
- **Phase 05:** Used Antigravity (Gemini Helium, XHigh effort) to implement `V4__create_payment_events.sql`, `com.tomato.live.payment.*` (`PaymentProperties`, `PaymentConfig`, `WebhookSignatureVerifier`, `PaymentRepository`, `PaymentWebhookService`, `PaymentWebhookController`, DTOs), `SecurityConfig` permitting only `POST /api/payments/webhook` without JWT, `scripts/send-payment.py` (Python stdlib signer), `SharedContainers.resetDatabase` (`TRUNCATE TABLE actors CASCADE` fixing the Phase 04 CI FK defect), `WebhookSignatureVerifierTest`, and `PaymentWebhookIT` (incl. 20-thread identical webhook race, payment-vs-cancel and payment-vs-accept races). Verified `.\mvnw.cmd -B clean verify` (`20` unit + `21` Testcontainers ITs passed), Docker rebuild (`tomato-live:local`, `V1`–`V4` applied), and full 14-step E2E HTTP workflow including restart persistence, idempotency replay, and payment replay rejection. Pushed as `947afb125b7b8ef4bdefea10c05cbd053498912d`; CI passed with zero warnings ([run 52062642690](https://github.com/VIVEK9902/tomato-live/actions/runs/52062642690)).
- **Phase 06:** Used Antigravity (Gemini Helium, XHigh effort) to verify test-cleanup isolation (added JDBC URL and Redis port guards inside `SharedContainers`), extend `GeoValidation` with Web Mercator Redis GEO bounds, add atomic Redis Lua scripts (`update_rider_location.lua`, `cleanup_stale_rider.lua`), implement `com.tomato.live.rider.*` (`RiderLocationController`, `RiderLocationService`, `RedisRiderLocationStore`, `RiderPresenceCleanup`, `RiderLocationUpdatedEvent`), wire post-commit pipelined GEO seeding in `EvalActorsService`, and add `GeoValidationTest` + `RiderLocationIT`. Verified `.\mvnw.cmd -B clean verify` (`22` unit + `27` Testcontainers ITs passed), Docker rebuild, OpenAPI check, 100-rider / 600-ping / 30s HTTP workload (`600/600` OK, `avg=63.58ms`, `p50=59.04ms`, `p95=110.50ms`, `max=141.27ms`, `geo_cardinality=100`), live scheduled stale sweep, and ping recovery. Pushed as `a73383ff12378523fe46495017877e6b844667c7` + Dockerfile syntax cleanup `4fb25e3e3b5a7443860a30ca80f86bee53f030d4`; CI passed with zero warnings ([run 52065162729](https://github.com/VIVEK9902/tomato-live/actions/runs/52065162729)).
- **Phase 07:** Used Antigravity (Gemini Helium, High effort) to implement `V5__create_dispatch_jobs_offers_assignments.sql`, `com.tomato.live.dispatch.*` (`DispatchProperties`, `DispatchConfig`, `DispatchJobRepository`, `OfferRepository`, `AssignmentRepository`, `DispatchService`, `DispatchWorker`, `OfferService`, `RiderOfferController`), transactional `READY` enqueue and `CANCELLED` cleanup in `OrderService`, and `DispatchIT`. Verified `.\mvnw.cmd -B clean verify` (`22` unit + `33` Testcontainers ITs passed). Pushed as `f8e793f53d0240dd43d0c1f84858ef180f031b2b`; CI passed ([run 52078605784](https://github.com/VIVEK9902/tomato-live/actions/runs/52078605784)).
- **Phase 08:** Used Antigravity (Gemini Helium, High effort) to implement `OfferAcceptanceService` (`TransactionTemplate` + `clock_timestamp()` + reservation conversion + sealed outcome committing expiry/expedite before `409 OFFER_EXPIRED`), `POST /api/riders/{id}/offers/{offerId}/accept`, `OrderAssignedEvent` / `OrderStatusChangedEvent` (`afterCommit`), strict active-assignment enforcement on `PICKED_UP`, single-release on `DELIVERED`/`CANCELLED`, and `DispatchConcurrencyIT` (all 12 critical race scenarios). Verified `.\mvnw.cmd -B clean verify` (`22` unit + `41` Testcontainers ITs passed), Docker rebuild (`V1`–`V5`), 18-step E2E + restart, real 30s timeout (`r1` offered `0.38s`, re-offered `30.52s`, late `r1` `409 OFFER_EXPIRED`, `r2` `200`), and 20-rider/60-order workload (`60/60` delivered, `0` duplicates, `0` cap violations, `ready_to_offer_avg=935.8ms`, `ready_to_offer_p95=2116.8ms`, `ready_to_assign_p95=3003.5ms`). Pushed as `2a8fe52ea5208caf24def1748822db2d3a3ffea4`; CI passed ([run 52079972769](https://github.com/VIVEK9902/tomato-live/actions/runs/52079972769), `success`, 0 warnings).
- **Phase 09:** Used Antigravity (Gemini Helium, High effort) to implement `com.tomato.live.tracking.*` (`TrackingController`, `TrackingService`, `TrackingSnapshotService`, `TrackingSubscriptionRegistry`, `TrackingEventListener`, `TrackingHeartbeatScheduler`, `EtaService`, `GeoDistanceCalculator`, `TrackingProperties`, `TrackingConfig`), batched `ActorRepository.findActiveActorIds`, optional ETA fields on `GET /api/orders/{id}`, and `SSE_*`/`ETA_*` configuration (`SSE_ASYNC_TIMEOUT_MS=1800000`). Added `EtaServiceTest`, `TrackingSubscriptionRegistryTest`, and real embedded-HTTP `TrackingSseIT` (10 streaming scenarios). Caught and fixed 4 real defects during verification: (1) `GlobalExceptionHandler` failing content negotiation (`406`/`500`) on SSE error responses when `Accept: text/event-stream` is sent (now writes JSON directly), (2) ternary auto-unboxing `NullPointerException` in `TrackingSnapshotService` when Redis is unavailable (`Boolean.valueOf(loc.online())`), (3) quiet `DEBUG` handling for `AsyncRequestNotUsableException` / `AsyncRequestTimeoutException` client disconnects, and (4) Tomcat `MimeHeaders` thread-safety race found in workload logs (now authorizes first, sets streaming headers on the request thread, and only then starts the background SSE delivery thread). Verified `.\mvnw.cmd -B clean verify` (`32` unit + `51` ITs = `83/83`), Docker rebuild, 20-step E2E SSE demonstration (`ETA 822→646→540→270→0`, reconnect hides live location), and `126.0s` sustained workload (`12` cap-2 riders all carrying 2 orders, `24/24` concurrent streams alive past `120s`, `600` events, `192` heartbeats, snapshot `avg=67.4ms`/`p95=86.4ms`, delivery `avg=26.0ms`/`p95=37.9ms`, `0` dupes/violations/errors, zero Tomcat log errors). Pushed as `aa2a7a42fff434eb1829818ce25c3226cd4a846a`; CI passed ([run 52087848144](https://github.com/VIVEK9902/tomato-live/actions/runs/52087848144), `success`).
- **Phase 10:** Used Antigravity (Gemini Helium, XHigh effort) to implement `com.tomato.live.support.*` (`AiProperties`, `DelaySlaProperties`, `SupportConfig`, `OrderDelayEvidenceRepository`, `DelayClassificationService`, `OrderSupportSnapshotService`, `SupportToolRegistry`, `SupportToolExecutor`, `GroundedAnswerService`, `GroqClient` for `openai/gpt-oss-20b`, `AiQuotaAndRateLimiter` with `rate_limit_window.lua`, `SupportService`, `AdminDelayService`, `SupportController`, `AdminDelayController`), batched `RedisRiderLocationStore.getLatestRiderLocations`, and full OpenAPI/Compose/env wiring. Added `DelayClassificationServiceTest` (6), `SupportToolAndGroundingTest` (3), and `SupportAndDelayIT` (4, using local HTTP stub — zero real Groq quota spent in tests/CI). Verified `docker compose config --quiet`, `.\mvnw.cmd -B clean verify` (`41` unit + `55` ITs = `96/96` passed), Docker rebuild (`390MB`, no `.env` in image, `GROQ_API_KEY` boolean-verified), 3 bounded real Groq smoke calls (`get_order_status` `1206ms`/`458` tok, `get_delivery_eta` `472ms`/`457` tok exact `eta=440s`, `classify_delay` `510ms`/`459` tok `RESTAURANT_PREPARATION_DELAY`), and `AI_ENABLED=false` Docker `FALLBACK` check (`67.0ms`, `404` ownership guard). Pushed as `0ffe6187de094ce8899b2b16ffde863bd9959f27`; CI passed ([run 52091582081](https://github.com/VIVEK9902/tomato-live/actions/runs/52091582081), `success`).
- **Phase 11:** Used Antigravity (Gemini Helium, XHigh effort) to add 3 missing dispatch race tests (`race13`–`race15`) to `DispatchConcurrencyIT`, create isolated disposable `docker-compose.perf.yml` (`tomato-live-perf`, ports `19090`/`15433`/`16380`, `AI_ENABLED=false`), refactor `scripts/send-payment.py` to share `scripts/simulator/payments.py`, build the reusable async simulator (`scripts/simulate.py`, `scripts/simulator/*`, `scripts/requirements-simulator.txt`, `scripts/test_simulator.py`), create read-only SQL invariant audit (`scripts/sql/verify-dispatch-invariants.sql`) and API contract regression (`scripts/check_contracts.py`), extend `.github/workflows/ci.yml` with simulator unit tests + isolated smoke/contract checks, fix the official `M1`–`M7`/`G1`/`G2`/`Bonus` mapping across docs, and author `docs/PERFORMANCE.md`. Verified `.\mvnw.cmd -B clean verify` (`41` unit + `58` ITs = `99/99`), `5/5` simulator unit tests, `15/15` API contract regression checks, and all 4 profiles with `db_audit=PASS` (`smoke`: 10/10, `saturation`: 12/12 held 10/10 slots with 2 waiting & 0 overbooking, `standard`/G2: 200/200 at `120.6 req/s`, `evaluation`: 300/300 in 120.02s injection / 133.32s total at `141.32 req/s`, `287` delivered / `295` assigned at cutoff, DB `ready_to_first_offer_ms` `p50=157.0ms`/`p95=276.6ms`, `0` double assignments, `0` capacity violations, `0` errors). Pushed as `902c4210ca370a644e707be97f0c9c2d87c83aad`; CI passed ([run 52095673073](https://github.com/VIVEK9902/tomato-live/actions/runs/52095673073), `success`).
- **Phase 12A:** Used Antigravity (Gemini Helium, XHigh effort) to scaffold `frontend/` with `create-vite v9.4.2` (`react-ts`), install approved libraries (`react-router-dom`, `axios`, `@tanstack/react-query`, `zustand`, `lucide-react`, `recharts`, `leaflet`, `react-leaflet`, `@types/leaflet`) without Tailwind or shadcn/ui, preserve default `App.css`/`index.css`, prepare 14 feature-oriented `src/` directories, add `frontend/.env.example`, update `.gitignore`, and add the `frontend-verify` Node 22 CI job (`npm ci`, `npm run lint`, `npm run build`). Pushed as `c137feba351ffc08f4e58e7be18837b10ed00b69`; CI passed ([run 52128435778](https://github.com/VIVEK9902/tomato-live/actions/runs/52128435778), `success`).
- **Phase 12B:** Preserved the owner's (Vivek Kumar) manual Tailwind CSS v4 integration (`tailwindcss@^4.3.5`, `@tailwindcss/vite@^4.3.5`, `frontend/vite.config.ts`, `frontend/src/index.css`) unchanged. Used Antigravity to audit `package-lock.json`, confirm local Windows `tsc -b && vite build` and `oxlint` pass, verify emitted Tailwind utilities and `@media (width >= 48rem)` on dev and preview responses, remove the probe, and rerun final `lint` and `build`. Pushed as `a5426cc1dfe4f2c56c73fc5331e77d605a57eb4b`; CI passed ([run 52133062663](https://github.com/VIVEK9902/tomato-live/actions/runs/52133062663), `success`). Browser viewport checks remain unverified (`chrome_devtools` MCP unavailable).
- **Phase 12C:** Used Antigravity to add exact-origin Spring Security CORS (`CorsProperties`, `SecurityConfig`, `application.yml`, `docker-compose.yml`, `.env.example`, `CorsPropertiesTest`, `CorsIT`), remove starter `frontend/src/App.css`, implement the complete React + TypeScript + Tailwind v4 live delivery demo (`HomePage`, `CustomerPage`, `RestaurantPage`, `RiderPage`, `AdminPage`, `AppShell`, `TrackingMap`, `OrderTimeline`, `StatusBadge`, `ErrorBanner`, `ProtectedRoute`, actor-bound Axios clients, chunked UTF-8 `SseStreamParser`, monotonic/terminal `trackingState`, in-memory Zustand `sessionStore`, session-level `useRiderMovementLoop`, `frontend/vercel.json`), add 10 focused Node tests (`frontend/tests/frontend.test.ts` wired into CI), and document Vercel setup in `docs/DEPLOYMENT.md`. Pushed as `ec61d6d0d0c3a02875bdfce16f87854df946e7ea`; CI passed ([run 52137867053](https://github.com/VIVEK9902/tomato-live/actions/runs/52137867053), `success`).
- **Phase 13 (Part A):** Used Antigravity to apply the reviewed map-teardown (`animate: false`) and `--base-url` signed payment command patch, deduplicate `frontend/src/index.css`, add strict `resolveApiConfig` production `VITE_API_BASE_URL` origin validation (refusing silent localhost fallback in prod builds), add cancellable bounded `GET /actuator/health` wake checking before `POST /api/eval/actors` on explicit **Start delivery demo** clicks (no write retries, no background keep-alive), expand frontend unit tests (`13/13`), run Playwright Chromium verification at `390px`/`768px`/`1440px` (tile-abort fallback/unmount + normal map + full live order flow), and update evaluator/deployment docs.
