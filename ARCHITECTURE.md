# Tomato Live — Architecture

> **Status:** Phases 01–11 are implemented and locally verified (CI green through Phase 10, [run 52091582081](https://github.com/VIVEK9902/tomato-live/actions/runs/52091582081)). See [docs/PERFORMANCE.md](docs/PERFORMANCE.md) for measured 200-order/300-order load and invariant audit results. Cloud provisioning on Railway remains pending.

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

## Implemented in Phase 05 (Signed Payment Webhook & Replay Protection)
- **Flyway `V4__create_payment_events.sql`:** Adds `payment_events` (`provider_event_id` globally `UNIQUE`, partial unique index `uq_payment_events_one_success_per_order` on `order_id WHERE event_type = 'payment.succeeded'`, `payload_hash`, `amount`, `processed_at`). `orders.paid_at` remains the sole authoritative payment indicator for `OrderStateMachine`; raw headers and secrets are never persisted.
- **Raw-body HMAC verification (`WebhookSignatureVerifier`):** Reads unchanged request bytes (`byte[]`) prior to JSON binding. Parses `X-Signature: t=<unix>,v1=<64-hex>` rejecting missing, duplicate, malformed, non-hex, overflow-prone, or out-of-window (`±300s`) timestamps. Computes `HMAC-SHA256(PAYMENT_WEBHOOK_SECRET, "<t>.<raw bytes>")` and compares with `MessageDigest.isEqual` (constant-time). Fails fast at startup if `PAYMENT_WEBHOOK_SECRET` is blank.
- **Transactional processing (`PaymentWebhookService`):** Checks `provider_event_id` uniqueness, locks target `orders` row (`SELECT ... FOR UPDATE`), re-checks replay, checks `paid_at` (`409 ALREADY_PAID`), checks `CANCELLED` (`409 ORDER_CANCELLED`), validates exact `BigDecimal` amount match (`409 AMOUNT_MISMATCH` without inserting an event), inserts via `ON CONFLICT (provider_event_id) DO NOTHING`, and sets `orders.paid_at` while incrementing `version` and leaving `status = PLACED`. Payment-vs-accept and payment-vs-cancel races serialize cleanly on the `orders` row lock; automated refunds are out of scope.
- **Security boundary:** `SecurityConfig` permits unauthenticated-by-JWT access **only** to `POST /api/payments/webhook`. `scripts/send-payment.py` (Python stdlib) signs exact serialized UTF-8 bytes from `PAYMENT_WEBHOOK_SECRET` env var without printing or accepting secrets on the CLI.

```mermaid
sequenceDiagram
    participant P as Payment Provider / Script
    participant API as PaymentWebhookController
    participant V as WebhookSignatureVerifier
    participant DB as PostgreSQL (TX)
    P->>API: POST /api/payments/webhook (raw bytes + X-Signature)
    API->>V: verify(X-Signature, raw bytes)
    V-->>API: OK (constant-time HMAC + ±300s check) or 401
    API->>DB: BEGIN + SELECT order FOR UPDATE
    DB-->>API: check replay / paid_at / CANCELLED / exact amount
    API->>DB: INSERT payment_events ON CONFLICT DO NOTHING
    API->>DB: UPDATE orders SET paid_at=now, version=version+1 (status stays PLACED)
    DB-->>API: COMMIT
    API-->>P: 200 {"received":true,"order_id":"...","payment_status":"PAID"}
```

## Implemented in Phase 06 (Rider Locations, Redis GEO & Offline Detection)
- **Redis key model (`RedisRiderLocationStore`, UTF-8 `StringRedisTemplate`):**
  - `tomato:riders:geo` — GEO index (`member = rider UUID`, **longitude first, latitude second** in `GEOADD`/`GEOSEARCH`).
  - `tomato:riders:last_seen` — ZSET (`member = rider UUID`, score = authoritative Redis `TIME` epoch milliseconds).
  - `tomato:rider:{id}:location` — Hash (`lat`, `lng`, `updated_at_ms`) with bounded TTL (`RIDER_SNAPSHOT_TTL_SECONDS`, default `180s`).
- **Atomic single-round-trip Lua scripts (`backend/src/main/resources/redis/`):**
  - `update_rider_location.lua` validates Web Mercator bounds (`lat ∈ [-85.05112878, 85.05112878]`, `lng ∈ [-180, 180]`), reads Redis `TIME`, refuses to regress a strictly newer timestamp, and executes `GEOADD` + `ZADD` + `HSET` + `EXPIRE` atomically.
  - `cleanup_stale_rider.lua` recomputes `TIME - ZSCORE >= threshold_ms` inside Lua before removing `GEO`, `last_seen`, and snapshot keys, preventing races when a fresh ping arrives mid-sweep and keeping multi-instance cleanup safe.
- **SQL vs Redis path:** The location write path executes **zero** PostgreSQL `INSERT`/`UPDATE` statements. JWT authentication (`JwtRoleAuthenticationConverter`) still performs one PK `SELECT` on `actors` per request to enforce immediate deactivation (`is_active = false`), separate from `online`/`offline` presence.
- **Offline detection & adaptive search:** Online iff `now_ms - last_seen_ms < 60000`. Enforced at query time (not only on sweep). `findNearbyOnlineRiders` runs `GEOSEARCH ... ASC COUNT <n> WITHDIST WITHCOORD` (never `COUNT ANY`), batches `ZSCORE` + `EXISTS` in one pipeline, filters offline/missing-snapshot riders, breaks distance ties deterministically by `riderId`, and doubles `n` (up to `1000`) when nearer riders are stale.
- **Evaluation seeding & future hooks:** `EvalActorsService` seeds riders into Redis GEO strictly **after** the PostgreSQL transaction commits (pipelined Lua calls, best-effort cleanup + `503 LOCATION_STORE_UNAVAILABLE` on failure). `RiderLocationService.recordLocation` publishes in-process `RiderLocationUpdatedEvent` only after successful Redis storage (Phase 09 SSE hook). Recovery after a Redis restart requires no migration — riders reappear on their next valid ping.

```mermaid
flowchart LR
    R["Rider App (5s ping)"] --> API["POST /api/riders/{id}/location"]
    API --> AUTH["JWT + actors PK SELECT (is_active)"]
    AUTH --> LUA["Redis Lua (atomic GEOADD + ZADD + HSET + EXPIRE via TIME)"]
    LUA --> EVT["RiderLocationUpdatedEvent (Phase 09 SSE hook)"]
    DISP["Future Dispatch Worker (Phase 07)"] --> SEARCH["GEOSEARCH ASC + Pipelined ZSCORE/EXISTS (adaptive expansion)"]
    SWEEP["RiderPresenceCleanup (10s batch)"] --> CLUA["cleanup_stale_rider.lua (re-check TIME)"]
```

## Implemented in Phase 07 (Durable Dispatch Queue & Timed Offers)
- **Flyway `V5__create_dispatch_jobs_offers_assignments.sql`:** Adds `dispatch_jobs` (one durable row per order, due/expired-lease partial indexes), `rider_offers` (`uq_pending_offer_per_order`, `uq_accepted_offer_per_order`, round attempt history, composite `UNIQUE (id, order_id, rider_id)`), and `rider_assignments` (composite FK referencing `(offer_id, order_id, rider_id)`, partial index on `released_at IS NULL`). Backfills any pre-existing `READY` unassigned orders safely.
- **Transactional enqueue (`OrderService.updateStatus`):** `ACCEPTED → READY` inserts `dispatch_jobs` inside the same database transaction (`ON CONFLICT DO NOTHING`) — zero Redis/matching work in the MVC handler. Permitted cancellations lock `order → dispatch_job → rider → offer`, cancel pending offers/jobs, and prepare active assignment release.
- **Worker & lease lifecycle (`DispatchWorker` + `DispatchService`):** Polls every `250ms` using `FOR UPDATE SKIP LOCKED` to claim due/expired-lease rows with a unique `claim_token` and `lease_until = clock_timestamp() + 10s`, committing immediately before Redis GEO lookup. External lookup expands candidate pages adaptively (`32 → 64 → ... → 1000`), batching SQL availability checks (zero N+1). Per-candidate reservation locks `order → dispatch_job → rider_profile → offer`, recomputes canonical load (`active assignments + unexpired PENDING offers < capacity`) under the rider row lock, creates a `30s` `PENDING` offer stamped with PostgreSQL `clock_timestamp()`, and parks the job in `WAITING_OFFER`. Every state write is conditional on `claim_token` and `lease_until > clock_timestamp()`.
- **Expiry & rounds:** Expired offers are filtered immediately at query time on `GET /api/riders/{id}/offers` (exact `{offers:[{offer_id,order_id}]}`) and transitioned to `EXPIRED` by the worker before selecting the next nearest candidate in the same `dispatch_round`. Exhausting all eligible riders advances `dispatch_round` after `DISPATCH_ROUND_COOLDOWN_MS`.
- **Redis vs PostgreSQL consistency:** Redis holds ephemeral location/presence; PostgreSQL is authoritative for orders, jobs, offers, and capacity. A tiny window exists between the Redis freshness recheck and DB commit (mitigated by rechecking freshness right before lock acquisition and again on acceptance in Phase 08).

## Implemented in Phase 08 (Atomic Offer Acceptance & Capacity Release)
- **Acceptance transaction (`OfferAcceptanceService`):** Uses `TransactionTemplate` (`READ_COMMITTED`) returning a sealed outcome so late-acceptance expiry + job expedite COMMIT cleanly before throwing `409 OFFER_EXPIRED`. Strict lock order: `order → dispatch_job → rider_profile → rider_offer`. Rechecks rider online freshness, converts the pending reservation without double counting (`active_assignments + other_unexpired_pending_offers + 1 <= capacity`), executes `UPDATE rider_offers SET status='ACCEPTED', accepted_at=clock_timestamp() WHERE ... AND expires_at > clock_timestamp()`, inserts unique `rider_assignments`, conditionally assigns `orders.assigned_rider_id` (`status='READY' AND assigned_rider_id IS NULL`), completes the job, and emits `OrderAssignedEvent` strictly **after commit**.
- **Pickup, delivery & cancellation (`OrderService`):** `READY → PICKED_UP` requires an active `rider_assignments` row matching the JWT rider (`released_at IS NULL`). `PICKED_UP → DELIVERED` and pre-pickup `CANCELLED` lock `order → dispatch_job → rider_profile`, release `rider_assignments` exactly once (`WHERE released_at IS NULL`), keep historical `assigned_rider_id` on delivered orders, and emit `OrderStatusChangedEvent` strictly via `TransactionSynchronization.afterCommit`.
- **Database uniqueness guarantees:** `dispatch_jobs` PK (`order_id`), `rider_offers` partial unique indexes (`uq_pending_offer_per_order`, `uq_accepted_offer_per_order`), `rider_assignments` PK (`order_id`) + `UNIQUE (offer_id)` + composite FK `(offer_id, order_id, rider_id)`.

## Implemented in Phase 09 (Real-Time SSE Tracking & Dynamic ETA)
- **Tracking module (`com.tomato.live.tracking`):** Single-deployable Spring MVC `SseEmitter` architecture (no WebFlux, WebSocket, Kafka, or RabbitMQ).
  - `GET /api/orders/{id}/track` (`produces = text/event-stream`): Authorizes `CUSTOMER` ownership strictly **before** setting `Cache-Control: no-cache, no-transform` / `X-Accel-Buffering: no` and **before** attaching the `SseEmitter` (preventing concurrent Tomcat `MimeHeaders` mutation between request and background delivery threads).
  - `GlobalExceptionHandler` writes JSON error envelopes directly to `HttpServletResponse` when clients send `Accept: text/event-stream` without `application/json`, ensuring `403 FORBIDDEN` and `404 ORDER_NOT_FOUND` never degrade into `406`/`500`. Client disconnects (`AsyncRequestNotUsableException`, `AsyncRequestTimeoutException`, committed-response `IOException`) log quietly at `DEBUG`.
- **Race-safe single-instance registry (`TrackingSubscriptionRegistry`):** Indexes `subscribersByOrder`, `ordersByRider`, and `orderStates` with bounded limits (`SSE_MAX_SUBSCRIBERS_TOTAL`, `SSE_MAX_SUBSCRIBERS_PER_ORDER`). Registers subscribers in an `initializing` state while buffering concurrent events before attaching the authoritative initial snapshot. Serializes outbound writes per subscriber on a bounded `trackingDeliveryExecutor` (`ArrayBlockingQueue`), coalescing redundant `location` pings while never dropping lifecycle or terminal events. Enforces monotonic `order_version` and `location` timestamps, idempotent cleanup keyed by `subscriptionId`, and strict isolation across multiple browser tabs per order and multiple orders per rider.
- **Event integration (`TrackingEventListener`):** Plain `@EventListener` (not `@TransactionalEventListener`) matching existing post-commit publication timings for `OrderAssignedEvent`, `OrderStatusChangedEvent`, and `RiderLocationUpdatedEvent`. Location pings perform **zero SQL queries** when the rider has no actively tracked orders.
- **Shared dynamic ETA (`EtaService` + `GeoDistanceCalculator`):** Great-circle Haversine distance × road-distance factor (`ETA_ROAD_DISTANCE_FACTOR`, default `1.25`) at assumed average speed (`ETA_AVERAGE_SPEED_KMPH`, default `25.0`), plus pickup handling allowance (`ETA_PICKUP_HANDLING_SECONDS`, default `90`) on `READY` orders only (dropped on `PICKED_UP`). Explicitly handles all 9 states (`PLACED`, `ACCEPTED`, `CANCELLED`, `DELIVERED`, `READY` unassigned/assigned/offline/unavailable, `PICKED_UP` online/offline/unavailable). Never fabricates coordinates or ETAs when Redis is unavailable or stale. Reused by both SSE tracking and `GET /api/orders/{id}`.
- **Reconciliation & heartbeats (`TrackingHeartbeatScheduler`):** Sends `: heartbeat` comments every `15s` (detecting dropped sockets and keeping proxy connections alive). Reconciles every `10s`: closes streams whose JWT expired or whose customer was deactivated (batched `ActorRepository.findActiveActorIds`), and emits `rider_offline` exactly once per online→offline transition (recovering with `rider_online` on the next fresh ping). Terminal orders (`DELIVERED`, `CANCELLED`) omit live `rider_location` (both live and on reconnect) and complete the stream cleanly.
- **Single-instance limitation:** Horizontal scaling across multiple backend replicas would require cross-instance fan-out (e.g., Redis Pub/Sub or PostgreSQL `LISTEN/NOTIFY`) before running more than one API instance.

```mermaid
flowchart LR
    RL["Rider Location API\nPOST /api/riders/{id}/location"] --> REDIS[("Redis GEO\n+ 60s Freshness")]
    REDIS --> EVT["RiderLocationUpdatedEvent\n(after Redis Lua)"]
    ORD["Order / Assignment TX\n(afterCommit events)"] --> HUB["TrackingService\n+ TrackingEventListener"]
    EVT --> HUB
    HUB --> ETA["EtaService\n(Haversine x 1.25 / 25 km/h)"]
    HUB --> REG["TrackingSubscriptionRegistry\n(single-instance, bounded pool)"]
    ETA --> REG
    REG --> SSE["GET /api/orders/{id}/track\n(SseEmitter, 30m timeout, 15s heartbeat)"]
    SSE --> CUST["Owning Customer"]
```

## Implemented in Phase 10 (Groq AI Support, Native Function Calling & Delay Classification)
- **Support module (`com.tomato.live.support`):** Uses Spring Boot `RestClient` (`JdkClientHttpRequestFactory`, no redirects, bounded `3s`/`10s` timeouts) against Groq's OpenAI-compatible Chat Completions endpoint (`openai/gpt-oss-20b`, `tool_choice: "required"`, `reasoning_effort: "low"`, `max_completion_tokens: 512`, `stream: false`). No LangChain4j, Spring AI, vector DB, or separate Python service.
- **Request-scoped authorization & anti-hallucination:** `POST /api/support/ask` validates `CUSTOMER` role, UUID format, question length (`<=500`), and order ownership strictly **before** spending rate-limit or AI quota. All three registered tools (`get_order_status`, `get_delivery_eta`, `classify_delay`) are **read-only and no-argument**, bound server-side to the authorized order context. `SupportToolExecutor` rejects unknown tool names, unexpected argument keys, malformed JSON, and any mismatched `order_id`. After Groq returns a tool choice (no DB locks held during HTTP), `OrderSupportSnapshotService` re-reads fresh authoritative PostgreSQL + Redis state and `GroundedAnswerService` renders deterministic factual prose — unconstrained model text is never trusted for status, ETA, delay cause, or mutation claims.
- **Quota protection, rate limits & fallback (`AiQuotaAndRateLimiter`):** Atomic Redis Lua fixed-window counters (`rate_limit_window.lua`) enforce `SUPPORT_REQUESTS_PER_MINUTE` (`429 RATE_LIMITED` + `Retry-After` per customer), `AI_PROVIDER_MAX_REQUESTS_PER_MINUTE` (`8`), and `AI_PROVIDER_DAILY_BUDGET` (`80`, resets `00:00 UTC`). An in-memory circuit breaker respects HTTP `429 Retry-After` and opens for `30s` after `3` consecutive failures. Any disabled flag, missing key, quota exhaustion, HTTP `429`/`401`/`403`/`5xx`, timeout, missing tool call, or invalid tool response degrades cleanly to `mode: "FALLBACK"` using the exact same authorized backend services.
- **Deterministic delay classification (`DelayClassificationService` & `GET /api/admin/delays`):** Classifies orders using real PostgreSQL timestamps, `dispatch_jobs.last_error_code` (`NO_ELIGIBLE_RIDER`, `ROUND_EXHAUSTED`, `LOCATION_STORE_UNAVAILABLE`), expired/pending `rider_offers`, `rider_assignments.assigned_at`, and Redis rider freshness (distinguishing Redis outage `UNKNOWN` from stale rider `RIDER_OFFLINE`, and ignoring historical expired offers once assigned). `GET /api/admin/delays` (`ADMIN` only) runs **1** bounded SQL query (`LIMIT 500`) + **1** pipelined Redis `getLatestRiderLocations` call with **zero AI calls**, reporting full bounded-window `summary` / `by_reason` counts plus `summary_truncated`. SLA thresholds (`300s/180s/1200s/120s/600s/1800s`) are configurable application assumptions.

```mermaid
flowchart LR
    C["Owning Customer"] --> AUTH["POST /api/support/ask\n(JWT + Ownership + Rate Limit)"]
    AUTH --> GROQ["Groq API\n(openai/gpt-oss-20b, tool_choice=required)"]
    GROQ -->|"validated tool name"| REG["SupportToolRegistry\n& SupportToolExecutor\n(read-only, no-arg allowlist)"]
    AUTH -. "disabled / 429 / timeout /\ninvalid tool / budget" .-> FB["Deterministic Fallback\n(mode=FALLBACK)"]
    FB --> REG
    REG --> ORD["OrderRepository\n+ DelayEvidence SQL"]
    REG --> TRK["RiderLocationService\n+ EtaService"]
    ORD --> DLY["DelayClassificationService"]
    TRK --> DLY
    DLY --> ANS["GroundedAnswerService\n(mode=AI or FALLBACK)"]
    ANS --> C
```

## Target Data Model Outline (Implemented Through V5)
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
