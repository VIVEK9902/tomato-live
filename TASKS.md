# Tomato Live — Implementation Tasks

| Phase | Scope | Mandatory / Optional | Status | Notes |
|---|---|---|---|---|
| 01 | Foundation, docs, Postgres/Redis Compose, Flyway, `/docs`, health, public repo | Mandatory | Done | Pushed `5c3cd91`; repo verified public |
| 02 | Dockerfile, GitHub Actions CI, public hosting smoke test | Mandatory | In Progress | Local Docker, tests, restart & dynamic `PORT` verified; push/CI next; Railway pending |
| 03 | JWT auth, roles, ownership, `POST /api/eval/actors` | Mandatory | Pending | — |
| 04 | Idempotent `POST /api/orders`, reads, state machine | Mandatory | Pending | — |
| 05 | Raw-body HMAC `POST /api/payments/webhook`, replay policy, paid gate | Mandatory | Pending | — |
| 06 | Redis GEO, 60s freshness window, distance search | Mandatory | Pending | — |
| 07 | Durable `dispatch_jobs`, polling worker, 30s timed offers & retries | Mandatory | Pending | — |
| 08 | Atomic offer accept, pickup, delivery, capacity release | Mandatory | Pending | — |
| 09 | Authenticated SSE tracking (`GET /api/orders/{id}/track`) & moving ETA | Mandatory | Pending | — |
| 10 | Grounded AI support (`POST /api/support/ask`) & deterministic ops report | Mandatory | Pending | — |
| 11 | Race tests, simulator (200/300 order profiles), contract regression | Mandatory | Pending | — |
| 12 | Atomic Redis rate limiting + optional minimal demo UI | Optional | Pending | Skip if time is tight |
| 13 | Public verification, full docs, secret scan, 20-min walkthrough prep | Mandatory | Pending | — |

## Phase 01 Checklist
- [x] Inspect workspace, Java 21, Maven, Docker, Git, and port usage
- [x] Configure `.gitignore`, `.git/info/exclude`, and `.gitattributes`
- [x] Scaffold `backend/` Spring Boot 3.5.16 project, Maven wrapper, and `V1__init_baseline.sql`
- [x] Create `docker-compose.yml`, `.env.example`, and ignored local `.env`
- [x] Implement `RootController`, `SecurityConfig`, `OpenApiConfig`, `ApiErrorResponse`, `InfrastructureHealthIndicator`
- [x] Write `AGENTS.md`, `ARCHITECTURE.md`, `TASKS.md`, and `README.md`
- [x] Start Docker Desktop, run `docker compose up -d`, and verify PostgreSQL + Redis health
- [x] Run `.\mvnw.cmd -B clean verify` (2 unit + 5 Testcontainers integration tests passed)
- [x] Boot app locally and verify `/`, `/actuator/health`, `/docs`, `/v3/api-docs`, and anonymous `401`
- [x] Restart app once to verify repeatable Flyway migration (1 row in `flyway_schema_history` and `service_metadata`)
- [x] Review staged diff, commit, push to public GitHub repo, and verify remote SHA + public visibility

## Phase 02 Checklist
- [x] Create multi-stage `Dockerfile` (Java 21 JDK build -> non-root JRE runtime) and `.dockerignore`
- [x] Extend `docker-compose.yml` with explicit project name `tomato-live`, shared network, and `app` profile backend service
- [x] Harden `application.yml` and `.env.example` for cloud deployment (`0.0.0.0`, graceful shutdown, Hikari pool, SSE timeout, no fake password fallback)
- [x] Create `.github/workflows/ci.yml` (`mvnw clean verify` + Docker build, minimal `contents: read` permissions)
- [x] Write `docs/DEPLOYMENT.md` for Railway setup and troubleshooting
- [x] Run local Docker/Compose checks, `mvnw clean verify` (2 unit + 5 ITs), `docker build` (`389MB`, non-root `tomato`), dynamic `PORT=9091` test, HTTP & graceful restart verification
- [ ] Commit, push to `origin main`, and verify GitHub Actions CI run
- [ ] Provision Railway services and verify live public HTTPS URL (backlog if account auth is pending)
