# Tomato Live

Production-style food delivery dispatch and live tracking backend built with Java 21, Spring Boot 3.5.16, PostgreSQL 16, Redis 7, Flyway, and OpenAPI.

## Feature Status

| Requirement | Description | Local | Live |
|---|---|---|---|
| Phase 01 | Spring Boot foundation, Postgres, Redis, Flyway, `/actuator/health`, Swagger UI `/docs` | Verified (2 unit + 5 Testcontainers ITs, live HTTP + restart check) | Public repo verified; live host pending |
| Phase 02 | Multi-stage `Dockerfile`, full-stack Compose, GitHub Actions CI, Railway guide | Verified (`2` unit + `5` ITs, `389MB` non-root image, HTTP/restart/PORT `9091` checks) | CI pending push; Railway provisioning pending (see `docs/DEPLOYMENT.md`) |
| M1 | Eval actor provisioning (`POST /api/eval/actors`) + scoped JWT auth | Not started (Phase 03) | Pending |
| M2 | Idempotent order creation, ownership, legal state transitions | Not started (Phase 04) | Pending |
| M3 | HMAC-SHA256 payment webhook, replay rejection, paid acceptance gate | Not started (Phase 05) | Pending |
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
| `EVAL_ENABLED` | `false` | Enables `POST /api/eval/actors` (Phase 03+) |
| `JWT_SECRET` | empty | Private signing key for JWTs (Phase 03+) |
| `JWT_ISSUER` / `JWT_AUDIENCE` | `tomato-live` / `tomato-live-api` | JWT claims (Phase 03+) |
| `PAYMENT_WEBHOOK_SECRET` | empty | Private HMAC secret for payment webhooks (Phase 05+) |
| `PAYMENT_WEBHOOK_TOLERANCE_SECONDS` | `300` | Webhook timestamp skew tolerance (Phase 05+) |
| `DISPATCH_SEARCH_RADIUS_KM` | `5.0` | Rider GEO search radius default (Phase 06+) |
| `RIDER_OFFLINE_SECONDS` | `60` | Rider freshness cutoff in seconds (Phase 06+) |
| `OFFER_TTL_SECONDS` | `30` | Dispatch offer lifetime in seconds (Phase 07+) |
| `SSE_ASYNC_TIMEOUT_MS` | `120000` | Spring MVC async timeout for future SSE streams (Phase 09+) |
| `GEMINI_MODEL` / `GEMINI_API_KEY` | empty | Gemini function-calling config (Phase 10+) |

## Test Access Plan
Scoped synthetic actors will be provisioned via flag-gated `POST /api/eval/actors` starting in Phase 03. No hard-coded credentials or permanent tokens are committed to this repository.

## AI Usage Log
- **Phase 01:** Used Antigravity (Gemini Helium, high effort) to inspect the workspace, scaffold `backend/` (Spring Boot 3.5.16, Flyway baseline, stateless security, OpenAPI `/docs`, `InfrastructureHealthIndicator`, unit + Testcontainers tests), `docker-compose.yml`, `.env.example`, `.gitignore`, `.gitattributes`, `scripts/start-local.ps1` (switched to relative `java -jar` launch to handle Unicode ancestor paths), and initial documentation. Executed Docker Compose health checks, `.\mvnw.cmd -B clean verify` (2 unit + 5 integration tests passed), live HTTP checks (`/`, `/actuator/health`, `/docs`, `/v3/api-docs`, anonymous `401`), and restart/Flyway repeatability verification. Pushed as `5c3cd91aafd131bc6a1275e161540c635d61ae5c`. Human review completed by Vivek Kumar.
- **Phase 02:** Used Antigravity (Gemini Helium, high effort) to create and review the multi-stage `Dockerfile`, `.dockerignore`, full-stack `docker-compose.yml` (`app` profile preserving existing project name/volume/network), cloud-ready `application.yml` and `.env.example`, `.github/workflows/ci.yml`, `docs/DEPLOYMENT.md`, and updated docs. Fixed Compose defects discovered during review (aligned `default` network key with existing `tomato-live_default` label, added `stop_grace_period: 25s`, passed through `SSE_ASYNC_TIMEOUT_MS`, bound backend host port to `127.0.0.1`, switched health check to runtime `$${PORT}`). Verified `docker compose config --quiet`, `.\mvnw.cmd -B clean verify` (2 unit + 5 Testcontainers ITs passed), `docker build` (`389MB`, non-root `tomato` UID `100`, no `.env`/secrets in image), startup (`6.701s`), internal Postgres/Redis connectivity, `/`, `/actuator/health`, `/docs` (relative `302` + HSTS under `X-Forwarded-Proto: https`), `/v3/api-docs` (`servers[0].url` = `https://tomato-live.up.railway.app` with forwarded headers), anonymous `401` JSON envelope, graceful shutdown (`ExitCode 143`) + restart with Flyway persistence (`1` row), and dynamic `PORT=9091`. Commit, push, and GitHub Actions verification are next; Railway cloud provisioning remains pending owner authentication. Human review by Vivek Kumar is pending.
