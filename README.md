# Tomato Live

Production-style food delivery dispatch and live tracking backend built with Java 21, Spring Boot 3.5.16, PostgreSQL 16, Redis 7, Flyway, and OpenAPI.

## Feature Status

| Requirement | Description | Local | Live |
|---|---|---|---|
| Phase 01 | Spring Boot foundation, Postgres, Redis, Flyway, `/actuator/health`, Swagger UI `/docs` | Verified (2 unit + 5 Testcontainers ITs, live HTTP + restart check) | Public repo verified; live host pending |
| Phase 02 | Multi-stage `Dockerfile`, full-stack Compose, GitHub Actions CI, Railway guide | Verified (`2` unit + `5` ITs, `389MB` non-root image, HTTP/restart/PORT `9091` checks) | CI green ([run 51973434305](https://github.com/VIVEK9902/tomato-live/actions/runs/51973434305)); Railway provisioning pending (see `docs/DEPLOYMENT.md`) |
| M1 | Eval actor provisioning (`POST /api/eval/actors`) + scoped JWT auth (`GET /api/auth/me`, `V2` actors) | Verified locally + CI ([run 51987706532](https://github.com/VIVEK9902/tomato-live/actions/runs/51987706532)) | Pending Railway deployment |
| M2 | Idempotent order creation, ownership, legal state transitions (`V3`, `POST/GET /api/orders`) | Verified locally (`20` unit + `21` ITs, 14-step Docker E2E) — Phase 04 CI FK fix lands in Phase 05 commit | Pending Railway deployment |
| M3 | HMAC-SHA256 payment webhook, replay rejection (`409 PAYMENT_REPLAY`), paid acceptance gate (`V4`) | Verified locally (`20` unit + `21` ITs incl. 20-thread replay & cancel/accept races, 14-step Docker E2E + restart) | Pending Railway deployment |
| M4 | Redis GEO rider location pings + 60s freshness filter | Not started (Phase 06) | Pending |
| M5 | Durable SQL dispatch worker, 30s timed offers, atomic accept & capacity release | Not started (Phases 07–08) | Pending |
| M6 | Authenticated SSE live tracking + moving ETA | Not started (Phase 09) | Pending |
| M7 | Grounded AI support + deterministic ops delay classification | Not started (Phase 10) | Pending |
| G1 | Race tests + load simulator (200/300 order profiles) | Not started (Phase 11) | Pending |
| G2 | Public deployment, docs, and walkthrough | Not started (Phases 02, 13) | Pending |
| Bonus | Redis rate limiting / minimal demo UI | Not started (Phase 12, optional) | Pending |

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

### 4. CI & Cloud Deployment
- **GitHub Actions CI:** `.github/workflows/ci.yml` runs `./mvnw -B clean verify` (unit + Testcontainers integration tests) and validates `docker build --tag tomato-live:ci .` on pushes and pull requests targeting `main`.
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
| `PAYMENT_WEBHOOK_SECRET` | empty | Private HMAC secret for payment webhooks (Phase 05+) |
| `PAYMENT_WEBHOOK_TOLERANCE_SECONDS` | `300` | Webhook timestamp skew tolerance (Phase 05+) |
| `DISPATCH_SEARCH_RADIUS_KM` | `5.0` | Rider GEO search radius default (Phase 06+) |
| `RIDER_OFFLINE_SECONDS` | `60` | Rider freshness cutoff in seconds (Phase 06+) |
| `OFFER_TTL_SECONDS` | `30` | Dispatch offer lifetime in seconds (Phase 07+) |
| `SSE_ASYNC_TIMEOUT_MS` | `120000` | Spring MVC async timeout for future SSE streams (Phase 09+) |
| `GEMINI_MODEL` / `GEMINI_API_KEY` | empty | Gemini function-calling config (Phase 10+) |

## Test Access Plan & Authentication (Phase 03)
- **Disposable evaluation actors (`POST /api/eval/actors`):** Public when `EVAL_ENABLED=true` (returns `404` when `false`). Never issues `ADMIN` actors. Initial rider Redis GEO presence seeding is deferred to Phase 06 (contract unchanged).
  ```powershell
  $body = '{"riders":2,"restaurants":1,"customers":1,"near":{"lat":16.5062,"lng":80.6480},"rider_capacity":2}'
  curl.exe -s -X POST -H "Content-Type: application/json" -d $body "http://127.0.0.1:9090/api/eval/actors"
  ```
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
- **Phase 05:** Used Antigravity (Gemini Helium, XHigh effort) to implement `V4__create_payment_events.sql`, `com.tomato.live.payment.*` (`PaymentProperties`, `PaymentConfig`, `WebhookSignatureVerifier`, `PaymentRepository`, `PaymentWebhookService`, `PaymentWebhookController`, DTOs), `SecurityConfig` permitting only `POST /api/payments/webhook` without JWT, `scripts/send-payment.py` (Python stdlib signer), `SharedContainers.resetDatabase` (`TRUNCATE TABLE actors CASCADE` fixing the Phase 04 CI FK defect), `WebhookSignatureVerifierTest`, and `PaymentWebhookIT` (incl. 20-thread identical webhook race, payment-vs-cancel and payment-vs-accept races). Verified `.\mvnw.cmd -B clean verify` (`20` unit + `21` Testcontainers ITs passed), Docker rebuild (`tomato-live:local`, `V1`–`V4` applied), and full 14-step E2E HTTP workflow including restart persistence, idempotency replay, and payment replay rejection. Dispatch jobs/workers remain pending Phase 07. Human review by Vivek Kumar is pending.
