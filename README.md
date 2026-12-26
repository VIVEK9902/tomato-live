# Tomato Live

Production-style food delivery dispatch and live tracking backend built with Java 21, Spring Boot 3.5.16, PostgreSQL 16, Redis 7, Flyway, and OpenAPI.

## Feature Status

| Requirement | Description | Local | Live |
|---|---|---|---|
| Phase 01 | Spring Boot foundation, Postgres, Redis, Flyway, `/actuator/health`, Swagger UI `/docs` | Verified (2 unit + 5 Testcontainers ITs, live HTTP + restart check) | Pending (Phase 02) |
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

### 2. Start PostgreSQL and Redis (loopback only)
```powershell
docker compose config --quiet
docker compose up -d
docker compose ps
```

Default host ports avoid common collisions:
- **PostgreSQL:** `127.0.0.1:5433` (container `5432`)
- **Redis:** `127.0.0.1:6380` (container `6379`)
- **API:** `http://127.0.0.1:9090`

### 3. Run unit and integration tests
```powershell
Push-Location backend
.\mvnw.cmd verify
Pop-Location
```

### 4. Start the backend locally
```powershell
.\scripts\start-local.ps1
```

Or on Linux/macOS:
```bash
cd backend
./mvnw spring-boot:run
```

### 5. Local URLs
- Root info: `http://127.0.0.1:9090/`
- Health check (no details exposed): `http://127.0.0.1:9090/actuator/health`
- Swagger UI: `http://127.0.0.1:9090/docs`
- OpenAPI JSON: `http://127.0.0.1:9090/v3/api-docs`

## Configuration Reference

| Variable | Default | Purpose |
|---|---|---|
| `PORT` | `9090` | HTTP server port |
| `POSTGRES_DB` | `tomato_live` | PostgreSQL database name |
| `POSTGRES_USER` | `tomato` | PostgreSQL user |
| `POSTGRES_PASSWORD` | local dev placeholder | PostgreSQL password (required in prod) |
| `POSTGRES_HOST_PORT` | `5433` | Host loopback port mapped to Postgres `5432` |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://127.0.0.1:5433/tomato_live` | JDBC connection URL |
| `REDIS_HOST_PORT` | `6380` | Host loopback port mapped to Redis `6379` |
| `REDIS_URL` | `redis://127.0.0.1:6380` | Redis URL (supports `rediss://` for TLS) |
| `EVAL_ENABLED` | `false` | Enables `POST /api/eval/actors` (Phase 03+) |
| `JWT_SECRET` | empty | Private signing key for JWTs (Phase 03+) |
| `JWT_ISSUER` / `JWT_AUDIENCE` | `tomato-live` / `tomato-live-api` | JWT claims (Phase 03+) |
| `PAYMENT_WEBHOOK_SECRET` | empty | Private HMAC secret for payment webhooks (Phase 05+) |
| `PAYMENT_WEBHOOK_TOLERANCE_SECONDS` | `300` | Webhook timestamp skew tolerance (Phase 05+) |
| `GEMINI_MODEL` / `GEMINI_API_KEY` | empty | Gemini function-calling config (Phase 10+) |

## Test Access Plan
Scoped synthetic actors will be provisioned via flag-gated `POST /api/eval/actors` starting in Phase 03. No hard-coded credentials or permanent tokens are committed to this repository.

## AI Usage Log
- **Phase 01:** Used Antigravity (Gemini Helium, high effort) to inspect the workspace, scaffold `backend/` (Spring Boot 3.5.16, Flyway baseline, stateless security, OpenAPI `/docs`, `InfrastructureHealthIndicator`, unit + Testcontainers tests), `docker-compose.yml`, `.env.example`, `.gitignore`, `.gitattributes`, `scripts/start-local.ps1` (switched to relative `java -jar` launch to handle Unicode ancestor paths), and initial documentation. Executed Docker Compose health checks, `.\mvnw.cmd -B clean verify` (2 unit + 5 integration tests passed), live HTTP checks (`/`, `/actuator/health`, `/docs`, `/v3/api-docs`, anonymous `401`), and restart/Flyway repeatability verification. Human review by Vivek Kumar is still pending.
