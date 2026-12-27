# Tomato Live — Architecture

> **Status:** Phases 01–04 are implemented and locally verified (CI green through Phase 03). Payment webhooks (Phase 05), Redis GEO (Phase 06), dispatch worker (Phases 07–08), SSE (Phase 09), AI support (Phase 10), and cloud provisioning remain planned/pending.

## System Overview

```mermaid
flowchart LR
    Client["Clients / Evaluator"] --> API["Spring Boot API\n(single deployable)"]
    API --> PG[("PostgreSQL 16\nSource of Truth\n+ dispatch_jobs queue")]
    API --> Redis[("Redis 7\nEphemeral GEO\n& 60s Freshness")]
    Worker["Polling Dispatch Worker\n(FOR UPDATE SKIP LOCKED)"] --> PG
    Worker --> Redis
    API --> SSE["SSE Tracking Hub\n(SseEmitter)"]
    Worker -. "post-commit events" .-> SSE
    API --> AI["Gemini Function Calling\n(scoped read-only tools)"]
    AI --> API
```

## Implemented in Phase 01
- `TomatoLiveApplication` — Spring Boot 3.5.16 / Java 21 entry point.
- `SecurityConfig` — Stateless API filter chain; disables form login, HTTP Basic, CSRF, and logout. Permits `/`, `/actuator/health`, `/docs`, `/swagger-ui/**`, and `/v3/api-docs/**`. Returns a uniform JSON `401`/`403` error envelope (`ApiErrorResponse`).
- `OpenApiConfig` — Configures OpenAPI 3 metadata and `bearerAuth` security scheme. Swagger UI is mounted at `/docs`.
- `RootController` — `GET /` returning service metadata and links to docs, schema, and health.
- `InfrastructureHealthIndicator` — Verifies live connectivity to PostgreSQL (`SELECT 1`) and Redis (`PING`). Default Spring Boot `db` and `redis` health indicators are disabled (`management.health.db.enabled: false`, `management.health.redis.enabled: false`) to avoid redundant checks and Redis `INFO` incompatibilities on restricted managed hosts. Public `/actuator/health` hides component details (`show-details: never`).
- `V1__init_baseline.sql` — Minimal idempotent Flyway migration (`service_metadata`) proving migration execution and safe restarts.

## Implemented in Phase 03 (Auth, Actors, Evaluation API)
- **Flyway `V2__create_actors_and_profiles.sql`:** Adds `actors` (`id`, `role`, `display_name`, `is_active`, `created_at`, `updated_at`, `UNIQUE (id, role)`), `customer_profiles`, `restaurant_profiles`, and `rider_profiles` (`capacity > 0`, lockable row for Phases 07–08 via `SELECT ... FOR UPDATE`). Composite `(actor_id, role)` foreign keys guarantee role/profile consistency declaratively. Live rider coordinates are intentionally excluded and deferred to Redis GEO (Phase 06).
- **JWT authentication (`com.tomato.live.auth`):** HS256 via Spring Security OAuth2 Resource Server + Nimbus (`JwtConfig`, `JwtProperties`, `JwtTokenService`, `ActorJwtValidator`, `JwtRoleAuthenticationConverter`). Requires a strictly Base64-encoded `JWT_SECRET` of ≥32 bytes (256 bits) — fails fast at startup if missing/weak. Pins `MacAlgorithm.HS256`, validates `iss`, `aud`, `exp`, `iat` (explicitly verified on the parsed `SignedJWT` payload so Spring cannot synthesize it), `jti`, UUID `sub`, and known `ActorRole`, and re-checks DB existence, `is_active = true`, and role match on every authenticated request.
- **Authorization & error handling:** `SecurityConfig` enables `@EnableMethodSecurity`, permits `ASYNC`/`ERROR` dispatches (preserving initial `REQUEST` auth for future SSE), keeps `POST /api/eval/actors` flag-gated (returns `404` when `EVAL_ENABLED=false`), and rejects all other unauthenticated business routes with uniform JSON. `RequestIdFilter` assigns/echoes `X-Request-Id` shared by security handlers and `GlobalExceptionHandler`. `CurrentActor` provides reusable `requireActor()`, `requireRole()`, and `requireSelfOrAdmin()` helpers.
- **Evaluation API (`com.tomato.live.evaluation`) & Admin CLI:** `POST /api/eval/actors` validates bounds/coordinates and batch-inserts `actors` + profiles inside one `@Transactional` boundary (`ActorProvisioningService`), returning exact snake_case JSON (`riders`, `restaurants`, `customers`, no wrapper, never `ADMIN`). Initial rider Redis GEO presence seeding is deferred to Phase 06. `GET /api/auth/me` verifies bearer tokens and returns the current actor (`capacity` included for riders only). `AdminProvisioningRunner` (`@Profile("admin-provision")`) is an operator-only CLI runner with no HTTP endpoint.

## Implemented in Phase 04 (Orders, Idempotency & State Machine)
- **Flyway `V3__create_orders_and_history.sql`:** Creates `orders` (FKs to `customer_profiles`, `restaurant_profiles`, `rider_profiles`; `NUMERIC(14,2)` positive total; declarative `CHECK` constraints enforcing paid-for-accepted, assigned-for-picked-up/delivered, and terminal timestamps; partial indexes for rider active load and `READY` unassigned queue), `order_status_history` (`UNIQUE (order_id, order_version)`), and `order_idempotency` (`PK (customer_id, idempotency_key)` with SHA-256 `request_hash` and saved `JSONB` creation snapshot).
- **Concurrency-safe idempotency (`OrderService.createOrder`):** Within one `@Transactional` block (`READ COMMITTED`), executes `INSERT INTO order_idempotency ... ON CONFLICT (customer_id, idempotency_key) DO NOTHING`. Concurrent identical callers block on PostgreSQL's unique index until the winner commits or rolls back; losing transactions re-read the committed row with a fresh snapshot, returning the saved `201` creation response verbatim on hash match (even after later status changes) or `409 IDEMPOTENCY_KEY_REUSED` on mismatch. Canonical SHA-256 fingerprint normalizes `total` to 2 decimals (`250` == `250.00`) and hashes omitted `delivery_location` as `"OMITTED"` so later default-address edits cannot break retries.
- **Centralized state machine (`OrderStateMachine`):** Single transition policy covering `PLACED → ACCEPTED | CANCELLED`, `ACCEPTED → READY | CANCELLED`, `READY → PICKED_UP | CANCELLED` (restaurant/admin cancel only), and `PICKED_UP → DELIVERED`. `OrderService.updateStatus` locks the order row with `SELECT ... FOR UPDATE` before validating role/ownership, legal edge, `paid_at` gate (`409 PAYMENT_REQUIRED`), and assignment (`409 RIDER_NOT_ASSIGNED`). `GET /api/orders/{id}` returns `404` for inaccessible orders; `GET /api/orders` paginates in SQL scoped by actor role. Extension points are reserved inside the `READY` and terminal transactions for Phases 07–08.

```mermaid
stateDiagram-v2
    [*] --> PLACED: "POST /api/orders (idempotent)"
    PLACED --> ACCEPTED: "RESTAURANT (requires paid_at)"
    PLACED --> CANCELLED: "CUSTOMER / RESTAURANT / ADMIN"
    ACCEPTED --> READY: "RESTAURANT"
    ACCEPTED --> CANCELLED: "CUSTOMER / RESTAURANT / ADMIN"
    READY --> PICKED_UP: "Assigned RIDER"
    READY --> CANCELLED: "RESTAURANT / ADMIN"
    PICKED_UP --> DELIVERED: "Assigned RIDER"
    DELIVERED --> [*]
    CANCELLED --> [*]
```

## Target Data Model Outline (Phases 05–08)
- `orders` — customer/restaurant refs, pickup/delivery coordinate snapshots, exact `NUMERIC` total, `paid_at`, `status` (`PLACED`, `ACCEPTED`, `READY`, `PICKED_UP`, `DELIVERED`, `CANCELLED`), nullable `assigned_rider_id`, version, timestamps.
- `order_status_history` — immutable audit trail of legal transitions.
- `order_idempotency` — unique `(customer_id, key)` storing request fingerprint and creation snapshot.
- `payment_events` — globally unique `provider_event_id` recording verified webhooks.
- `dispatch_jobs` — durable queue keyed by `order_id` with `due_at`, `state`, `attempts`, `lease_until`, `claim_token`, `last_error_code`.
- `offers` — pending/terminal offer lifecycle with partial unique index enforcing at most one pending offer per order.
- `assignments` — unique `order_id`, `rider_id`, `accepted_offer_id`, `released_at`.

## Containerization & Cloud Deployment Topology (Phase 02)
- **Root `Dockerfile`:** Two-stage build using `eclipse-temurin:21-jdk-alpine` (copies Maven wrapper + `pom.xml` first for layer caching, builds the JAR) and `eclipse-temurin:21-jre-alpine` (non-root user `tomato`, UID `100`, shell-via-exec-form entrypoint `["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]` so `$JAVA_OPTS` expands and Java runs as PID 1 receiving `SIGTERM` directly, BusyBox `wget` health check against `http://127.0.0.1:${PORT}/actuator/health`). Local image size: `389MB` (`121,219,529` bytes compressed), containing only `/app/app.jar` (`49.3MB`).
- **Docker Compose (`name: tomato-live`):** Preserves the `tomato_live_pgdata` volume and `tomato-live_default` network (`default` key) regardless of directory rename. Default `docker compose up -d` starts `postgres` + `redis` for host-run dev (Workflow A). `docker compose --profile app up -d --build` adds the containerized `backend` (loopback-bound `127.0.0.1:${PORT}`, `stop_grace_period: 25s`, `SSE_ASYNC_TIMEOUT_MS` passthrough, runtime `$${PORT}` health check) talking to `postgres:5432` and `redis:6379` (Workflow B).
- **Cloud target (Railway — pending owner provisioning):** Single `backend` service built from the root `Dockerfile`, binding `0.0.0.0:${PORT}` with `shutdown: graceful` (20s timeout), `forward-headers-strategy: framework` (relative `/swagger-ui/index.html` redirect + HSTS under HTTPS reverse proxies), and small-tier Hikari pool defaults (`max=10`, `min-idle=2`). Managed PostgreSQL and Redis stay on the private network only. See [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md).

## Key Design Decisions and Trade-offs
1. **PostgreSQL `dispatch_jobs` instead of a second message broker (Kafka / Redis Streams):** Marking an order `READY` and enqueueing its dispatch job happen inside one ACID transaction, eliminating dual-write/publish failures while staying simple enough for one deployable and a 20-minute walkthrough.
2. **Redis GEO solely for ephemeral coordinates:** Rider pings every 5s avoid SQL write amplification; freshness is tracked via a server-timestamped sorted set (60s cutoff). If Redis restarts, riders reappear on their next ping.
3. **Strict lock order (`order -> job -> rider -> offer`):** Prevents deadlocks across dispatch, acceptance, delivery, and cancellation transactions. External Redis lookups happen outside database claim locks.
4. **Hard deadline check with `clock_timestamp()`:** Guards against a rider transaction acquiring the lock just after the 30-second offer window expires.
5. **Single-instance SSE initially:** Uses bounded `SseEmitter` registries keyed by order and rider. Multi-instance deployments would require cross-instance fan-out (e.g., Redis Pub/Sub or Postgres LISTEN/NOTIFY) before scaling horizontally.

## Planned Failure Recovery
- **Worker crash after job claim:** Short leases (`lease_until`) allow another poll cycle to reclaim expired jobs safely; final writes validate `claim_token`.
- **No eligible riders:** Job parks with capped backoff + jitter and retries until a fresh rider under capacity appears or order is cancelled.
- **Redis outage:** Dispatch declines new matching and requeues jobs; stale coordinates are never used for assignment.
- **LLM timeout or invalid output:** Support endpoint falls back to deterministic scoped tool execution and labels the response mode `fallback`.
