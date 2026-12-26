# Tomato Live — Architecture

> **Status:** Phase 01 foundation is implemented. Domain modules (auth, orders, payments, Redis GEO, dispatch worker, SSE, AI support) are planned in subsequent phases and shown below as the target architecture.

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

## Target Data Model Outline (Phases 03–08)
- `actors` — UUID, role (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), coordinates, rider capacity.
- `orders` — customer/restaurant refs, pickup/delivery coordinate snapshots, exact `NUMERIC` total, `paid_at`, `status` (`PLACED`, `ACCEPTED`, `READY`, `PICKED_UP`, `DELIVERED`, `CANCELLED`), nullable `assigned_rider_id`, version, timestamps.
- `order_status_history` — immutable audit trail of legal transitions.
- `order_idempotency` — unique `(customer_id, key)` storing request fingerprint and creation snapshot.
- `payment_events` — globally unique `provider_event_id` recording verified webhooks.
- `dispatch_jobs` — durable queue keyed by `order_id` with `due_at`, `state`, `attempts`, `lease_until`, `claim_token`, `last_error_code`.
- `offers` — pending/terminal offer lifecycle with partial unique index enforcing at most one pending offer per order.
- `assignments` — unique `order_id`, `rider_id`, `accepted_offer_id`, `released_at`.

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
