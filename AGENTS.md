# AGENTS.md — Tomato Live Engineering Rules

This document governs AI-assisted and human engineering work in this repository. Never commit secrets, `.env` files, tokens, signing values, or private working notes (`Tomato-Live-Antigravity.md`).

## Stack and Layout
- **Runtime:** Java 21, Maven Wrapper (`backend/mvnw` / `backend/mvnw.cmd`), Spring Boot 3.5.x
- **Persistence:** PostgreSQL 16 (Spring JDBC, parameterized SQL, Flyway migrations)
- **Ephemeral state:** Redis 7 (Spring Data Redis, GEO indexing planned in Phase 06)
- **API / Docs:** Spring MVC, Spring Security (stateless JWT resource server in Phase 03), Springdoc OpenAPI at `/docs`
- **Tests:** JUnit 5, Spring Boot Test, Testcontainers (real PostgreSQL and Redis — never substitute H2 for locking/concurrency tests)
- **Packages:** Organize under `com.tomato.live` by feature. Keep controllers thin, DTOs explicit (Java records), and transaction boundaries visible. Avoid Lombok.

## Fixed Public API Contract (exact paths, snake_case JSON, string IDs)
- `POST /api/eval/actors` — flag-gated (`EVAL_ENABLED=true`) synthetic actor provisioning
- `POST /api/orders` — customer bearer JWT + `Idempotency-Key`
- `POST /api/orders/{id}/status` — role- and ownership-checked state transitions
- `GET /api/orders/{id}` — authorized order snapshot
- `POST /api/payments/webhook` — raw-body `X-Signature` HMAC-SHA256 verification (no JWT)
- `POST /api/riders/{id}/location` — rider self location ping (~5s cadence)
- `GET /api/riders/{id}/offers` — rider self, active unexpired offers only
- `POST /api/riders/{id}/offers/{offerId}/accept` — atomic deadline, ownership, and capacity enforcement
- `GET /api/orders/{id}/track` — customer bearer JWT, `text/event-stream` SSE tracking + ETA
- `POST /api/support/ask` — customer bearer JWT, grounded AI tool calls + deterministic fallback
- `GET /docs` — public Swagger UI (OpenAPI JSON at `/v3/api-docs`)

## Core Architectural Invariants
1. **Durable SQL queue:** PostgreSQL `dispatch_jobs` (with `FOR UPDATE SKIP LOCKED`) owns matching and offer expiry. `READY` and its job commit in the same transaction. No dispatch logic inside MVC handlers.
2. **Consistent lock order:** `order -> job -> rider -> offer` for multi-row business transactions. Standalone job claims release locks before external Redis lookups.
3. **Capacity accounting:** Single canonical load = active unreleased assignments + unexpired pending offers. Accepting converts one reservation into one assignment under the rider row lock.
4. **Hard offer deadlines:** Enforced with PostgreSQL wall clock (`clock_timestamp()`) after lock acquisition.
5. **Payment gating:** Order status stays `PLACED` after payment; restaurant acceptance is a separate action gated on paid state.
6. **Uniform error envelope:** `{"error":{"code":"...","message":"...","request_id":"..."}}` with no stack traces.

## Validation Commands (Windows PowerShell)
```powershell
docker compose config --quiet
docker compose up -d
Push-Location backend; .\mvnw.cmd verify; Pop-Location
```

## Checkpoint Policy
- Execute one phase at a time.
- Inspect `git status --short` and `git diff --check` before staging.
- Stage explicit file paths only (never `git add .` or `git add -A`).
- Verify staged diffs contain no secrets or unrelated files before committing.
- Push to `origin main` and compare `git rev-parse HEAD` with `git ls-remote origin refs/heads/main`.
- Never claim tests, builds, or deployments passed without actual execution evidence.
