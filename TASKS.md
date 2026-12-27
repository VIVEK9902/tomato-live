# Tomato Live — Implementation Tasks

| Phase | Scope | Mandatory / Optional | Status | Notes |
|---|---|---|---|---|
| 01 | Foundation, docs, Postgres/Redis Compose, Flyway, `/docs`, health, public repo | Mandatory | Done | Pushed `5c3cd91`; repo verified public |
| 02 | Dockerfile, GitHub Actions CI, public hosting smoke test | Mandatory | In Progress | Local Docker & CI passed ([run 51973434305](https://github.com/VIVEK9902/tomato-live/actions/runs/51973434305)); Railway pending |
| 03 | JWT auth, roles, ownership, `POST /api/eval/actors` | Mandatory | Done (Local + CI) | Pushed `118212f`; CI passed ([run 51987706532](https://github.com/VIVEK9902/tomato-live/actions/runs/51987706532)) |
| 04 | Idempotent `POST /api/orders`, reads, state machine | Mandatory | Done (Local) | Pushed `1deda9a`; CI [52061145195](https://github.com/VIVEK9902/tomato-live/actions/runs/52061145195) failed on test cleanup FK ordering — fixed in Phase 05 |
| 05 | Raw-body HMAC `POST /api/payments/webhook`, replay policy, paid gate | Mandatory | Done (Local + CI) | Pushed `947afb1`; CI passed ([run 52062642690](https://github.com/VIVEK9902/tomato-live/actions/runs/52062642690), 0 warnings) |
| 06 | Redis GEO, 60s freshness window, distance search | Mandatory | Done (Local + CI) | Pushed `a73383f` + fix `4fb25e3`; CI passed ([run 52065162729](https://github.com/VIVEK9902/tomato-live/actions/runs/52065162729), 0 warnings) |
| 07 | Durable `dispatch_jobs`, polling worker, 30s timed offers & retries | Mandatory | Done (Local + CI) | Pushed `f8e793f`; CI passed ([run 52078605784](https://github.com/VIVEK9902/tomato-live/actions/runs/52078605784)) |
| 08 | Atomic offer accept, pickup, delivery, capacity release | Mandatory | Done (Local + CI) | Pushed `2a8fe52`; CI passed ([run 52079972769](https://github.com/VIVEK9902/tomato-live/actions/runs/52079972769), 0 warnings) |
| 09 | Authenticated SSE tracking (`GET /api/orders/{id}/track`) & moving ETA | Mandatory | Done (Local + CI) | Pushed `aa2a7a4`; CI passed ([run 52087848144](https://github.com/VIVEK9902/tomato-live/actions/runs/52087848144)) |
| 10 | Grounded AI support (`POST /api/support/ask`) & deterministic ops report (`M7`) | Mandatory | Done (Local + CI) | Pushed `0ffe618`; CI passed ([run 52091582081](https://github.com/VIVEK9902/tomato-live/actions/runs/52091582081)) |
| 11 | Race tests (`G1`), load simulator 200/300 orders (`G2`), SQL audit & contract regression | Mandatory | Done (Local + CI) | Pushed `902c421`; CI passed ([run 52095673073](https://github.com/VIVEK9902/tomato-live/actions/runs/52095673073)) |
| 12A | React + TypeScript Vite frontend initialization (no Tailwind/shadcn/UI yet) | Setup | Done (Local + CI) | Pushed `c137feba`; CI passed ([run 52128435778](https://github.com/VIVEK9902/tomato-live/actions/runs/52128435778)) |
| 12B | Verify owner's manual Tailwind CSS v4 setup & frontend build | Setup | Done (Local + CI) | Pushed `a5426cc`; CI passed ([run 52133062663](https://github.com/VIVEK9902/tomato-live/actions/runs/52133062663)); browser check unverified |
| 12C | Backend CORS + full React live delivery demo + tests + Vercel SPA config | Integration | Done (Local + CI) | Pushed `ec61d6d`; CI passed ([run 52137867053](https://github.com/VIVEK9902/tomato-live/actions/runs/52137867053)) |
| 13A | Map teardown fix, `--base-url` payment command, CSS dedup, prod API origin guard, cold-start health check, Playwright E2E | Release Prep | Done (Local) | `oxlint` `0/0`, `13/13` tests, 3 origin builds, Playwright Chromium E2E passed (`0` page errors); push/CI next |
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
- [x] Commit, push to `origin main` (`50a2ca0`), and verify GitHub Actions CI run ([51973434305](https://github.com/VIVEK9902/tomato-live/actions/runs/51973434305), `success`)
- [ ] Provision Railway services and verify live public HTTPS URL (backlog if account auth is pending)

## Phase 03 Checklist
- [x] Add forward-only `V2__create_actors_and_profiles.sql` with composite `(actor_id, role)` foreign keys and positive rider capacity
- [x] Implement HS256 JWT generation/validation (`JwtProperties`, `JwtConfig`, `JwtTokenService`, `ActorJwtValidator`, `JwtRoleAuthenticationConverter`, `CurrentActor`)
- [x] Extend `SecurityConfig`, add `RequestIdFilter` + `GlobalExceptionHandler` + `ApiException` + `GeoValidation`
- [x] Implement `POST /api/eval/actors` (flag-gated, batch insert, exact contract, no `ADMIN`), `GET /api/auth/me`, and `AdminProvisioningRunner` (`@Profile("admin-provision")`)
- [x] Update OpenAPI annotations (`/api/eval/actors` unauthenticated, `/api/auth/me` with `bearerAuth`) and upgrade CI actions (`checkout@v7`, `setup-java@v6`, `upload-artifact@v7`)
- [x] Run `.\mvnw.cmd -B clean verify` (`11` unit + `13` Testcontainers ITs passed; 410-actor batch provisioned in `687 ms`)
- [x] Verify Docker rebuild, `EVAL_ENABLED=false` (`404`), `EVAL_ENABLED=true` (`200`), `/api/auth/me` (all roles + `401`), restart token validity, and Flyway `V1` + `V2`
- [x] Commit, push to `origin main` (`118212f`), and verify GitHub Actions CI run ([51987706532](https://github.com/VIVEK9902/tomato-live/actions/runs/51987706532), `success`, 0 warnings)

## Phase 04 Checklist
- [x] Add forward-only `V3__create_orders_and_history.sql` (`orders`, `order_status_history`, `order_idempotency`) with declarative `CHECK` constraints and partial indexes
- [x] Implement `OrderStateMachine`, `OrderAuthorizationService`, `OrderRepository`, `OrderService`, `OrderController`, and `Hashing`
- [x] Implement `POST /api/orders` (idempotent, `201`), `POST /api/orders/{id}/status` (`SELECT ... FOR UPDATE`), `GET /api/orders/{id}` (`404` for inaccessible), and paginated `GET /api/orders`
- [x] Add `OrderStateMachineTest` (all 36 edge pairs + role/gate rules) and `OrderIT` (idempotency, 20-thread concurrent create, cancel-vs-accept race, lifecycle, pagination)
- [x] Run `.\mvnw.cmd -B clean verify` (`16` unit + `18` Testcontainers ITs passed)
- [x] Commit, push to `origin main` (`1deda9a`), and inspect CI run ([52061145195](https://github.com/VIVEK9902/tomato-live/actions/runs/52061145195) — failed due to `DELETE FROM actors` FK ordering on Linux; fixed in Phase 05 via `SharedContainers.resetDatabase`)

## Phase 05 Checklist
- [x] Add forward-only `V4__create_payment_events.sql` (`provider_event_id` unique + partial unique `payment.succeeded` index per order)
- [x] Implement `PaymentProperties`, `PaymentConfig`, `WebhookSignatureVerifier` (constant-time raw-body HMAC-SHA256, ±300s tolerance, strict parsing), `PaymentRepository`, `PaymentWebhookService`, `PaymentWebhookController`, and DTOs
- [x] Permit only `POST /api/payments/webhook` without JWT in `SecurityConfig` and document OpenAPI
- [x] Create Python stdlib simulation helper `scripts/send-payment.py` (reads secret from env only)
- [x] Fix cross-test FK cleanup ordering with `SharedContainers.resetDatabase` (`TRUNCATE TABLE actors CASCADE`) and add `WebhookSignatureVerifierTest` + `PaymentWebhookIT` (incl. 20-thread replay race, cancel/accept races)
- [x] Run `.\mvnw.cmd -B clean verify` (`20` unit + `21` Testcontainers ITs passed)
- [x] Rebuild Docker image (`tomato-live:local`), confirm `V1`–`V4`, and execute full 14-step E2E HTTP workflow incl. restart persistence
- [x] Commit, push to `origin main` (`947afb1`), and verify GitHub Actions CI run ([52062642690](https://github.com/VIVEK9902/tomato-live/actions/runs/52062642690), `success`, 0 warnings)

## Phase 06 Checklist
- [x] Confirm `SharedContainers.resetDatabase` is test-only and add JDBC URL + Redis port safety guards
- [x] Add Web Mercator validation (`GeoValidation.requireValidRedisGeoCoordinates`) and atomic Lua scripts (`update_rider_location.lua`, `cleanup_stale_rider.lua`)
- [x] Implement `com.tomato.live.rider.*` (`RiderLocationController`, `RiderLocationService`, `RedisRiderLocationStore`, `RiderPresenceCleanup`, `RiderLocationUpdatedEvent`)
- [x] Wire post-commit pipelined Redis GEO seeding into `EvalActorsService` (exact contract preserved, `503` + best-effort cleanup on Redis failure)
- [x] Add `GeoValidationTest` and `RiderLocationIT` (auth, lng/lat order, adaptive search past 30 stale riders, 60s boundary, cleanup race, 100-rider seeding, real connection-refused `503`, recovery)
- [x] Run `.\mvnw.cmd -B clean verify` (`22` unit + `27` Testcontainers ITs passed)
- [x] Rebuild Docker, verify HTTP/OpenAPI, run 100-rider / 600-ping / 30s workload (`600/600` OK, `p50=59.04ms`, `p95=110.50ms`, `geo_cardinality=100`), verify live sweep & recovery
- [x] Commit, push to `origin main` (`a73383f` + `4fb25e3`), and verify GitHub Actions CI run ([52065162729](https://github.com/VIVEK9902/tomato-live/actions/runs/52065162729), `success`, 0 warnings)

## Phase 07 Checklist
- [x] Add forward-only `V5__create_dispatch_jobs_offers_assignments.sql` with partial unique indexes and composite assignment FK
- [x] Implement `com.tomato.live.dispatch.*` (`DispatchProperties`, `DispatchConfig`, `DispatchJobRepository`, `OfferRepository`, `AssignmentRepository`, `DispatchService`, `DispatchWorker`, `OfferService`, `RiderOfferController`)
- [x] Wire transactional `READY` enqueue and `CANCELLED` job/offer cleanup in `OrderService`
- [x] Add `DispatchIT` covering durable enqueue, rollback, worker paused, nearest/offline/disabled/full/far/expansion filtering, cap 1, expiry, next rider, rounds, cancellation, lease recovery, and 8-worker race
- [x] Run `.\mvnw.cmd -B clean verify` (`22` unit + `33` Testcontainers ITs passed)
- [x] Commit, push to `origin main` (`f8e793f`), and verify GitHub Actions CI run ([52078605784](https://github.com/VIVEK9902/tomato-live/actions/runs/52078605784), `success`)

## Phase 08 Checklist
- [x] Implement `OfferAcceptanceService` (`TransactionTemplate` + `clock_timestamp()` + reservation conversion + post-commit `OrderAssignedEvent`)
- [x] Expose `POST /api/riders/{id}/offers/{offerId}/accept` with OpenAPI docs
- [x] Integrate active-assignment check on `PICKED_UP`, single-release on `DELIVERED`/`CANCELLED`, and `afterCommit` `OrderStatusChangedEvent`
- [x] Add `DispatchConcurrencyIT` (all 12 critical concurrency race scenarios) and update `OrderIT` to use real offer/assignment fixtures
- [x] Run `.\mvnw.cmd -B clean verify` (`22` unit + `41` Testcontainers ITs passed)
- [x] Rebuild Docker, verify 18-step E2E + restart, real 30s timeout (`30.52s` re-offer, `409 OFFER_EXPIRED`), and 20-rider/60-order workload (`60/60`, `0` duplicates, `0` cap violations)
- [x] Commit, push to `origin main` (`2a8fe52`), and verify GitHub Actions CI run ([52079972769](https://github.com/VIVEK9902/tomato-live/actions/runs/52079972769), `success`, 0 warnings)

## Phase 09 Checklist
- [x] Implement `com.tomato.live.tracking.*` (`TrackingController`, `TrackingService`, `TrackingSnapshotService`, `TrackingSubscriptionRegistry`, `TrackingEventListener`, `TrackingHeartbeatScheduler`, `EtaService`, `GeoDistanceCalculator`, `TrackingProperties`, `TrackingConfig`)
- [x] Add batched `ActorRepository.findActiveActorIds`, optional ETA fields on `GET /api/orders/{id}`, and `SSE_*`/`ETA_*` env wiring (`SSE_ASYNC_TIMEOUT_MS=1800000`)
- [x] Fix `GlobalExceptionHandler` JSON error responses for `Accept: text/event-stream`, quiet async disconnects, `TrackingSnapshotService` auto-unboxing NPE, and Tomcat `MimeHeaders` header-ordering race
- [x] Add `EtaServiceTest` (5), `TrackingSubscriptionRegistryTest` (5), and real embedded-HTTP `TrackingSseIT` (10)
- [x] Run `.\mvnw.cmd -B clean verify` (`32` unit + `51` Testcontainers ITs = `83/83` passed)
- [x] Rebuild Docker image (`tomato-live:local`), verify OpenAPI (`GET /api/orders/{id}/track`, `bearerAuth`, `text/event-stream`), run 20-step E2E SSE demo (`ETA 822→646→540→270→0`, reconnect hides live location), and run `126.0s` sustained workload (`24/24` streams alive past `120s`, `12` cap-2 riders all carrying 2 orders, `600` events, `192` heartbeats, `avg=26.0ms`/`p95=37.9ms`, `0` Tomcat/HTTP/cap/auth errors)
- [x] Commit, push to `origin main` (`aa2a7a4`), and verify GitHub Actions CI run ([52087848144](https://github.com/VIVEK9902/tomato-live/actions/runs/52087848144), `success`)

## Phase 10 Checklist
- [x] Implement `com.tomato.live.support.*` (`AiProperties`, `DelaySlaProperties`, `SupportConfig`, `OrderDelayEvidenceRepository`, `DelayClassificationService`, `OrderSupportSnapshotService`, `SupportToolRegistry`, `SupportToolExecutor`, `GroundedAnswerService`, `GroqClient`, `AiQuotaAndRateLimiter`, `SupportService`, `AdminDelayService`, `SupportController`, `AdminDelayController`)
- [x] Add `rate_limit_window.lua` and batched `RedisRiderLocationStore.getLatestRiderLocations` (1 pipeline round trip)
- [x] Wire `AI_*`, `GROQ_API_KEY`, and delay SLA env vars across `application.yml`, `docker-compose.yml`, and `.env.example` (defaults disabled in CI/Compose)
- [x] Add `DelayClassificationServiceTest` (6), `SupportToolAndGroundingTest` (3), and `SupportAndDelayIT` (4, local Groq stub — zero real quota consumed)
- [x] Run `docker compose config --quiet` and `.\mvnw.cmd -B clean verify` (`41` unit + `55` ITs = `96/96` passed)
- [x] Rebuild Docker (`390MB`, no `.env` in image), verify OpenAPI, run 3 bounded live Groq `openai/gpt-oss-20b` smoke calls (`get_order_status`, `get_delivery_eta`, `classify_delay`), and verify `AI_ENABLED=false` `FALLBACK` mode (`67.0ms`) + `404` ownership guard
- [x] Commit, push to `origin main` (`0ffe618`), and verify GitHub Actions CI run ([52091582081](https://github.com/VIVEK9902/tomato-live/actions/runs/52091582081), `success`)

## Phase 11 Checklist
- [x] Add `race13`–`race15` to `DispatchConcurrencyIT` (all 14 race scenarios covered across Testcontainers suites)
- [x] Create isolated disposable `docker-compose.perf.yml` (`tomato-live-perf`, `AI_ENABLED=false`, ephemeral runtime secrets)
- [x] Refactor `scripts/send-payment.py` to reuse `scripts/simulator/payments.py` (exact CLI preserved)
- [x] Build reusable async simulator (`scripts/simulate.py`, `scripts/simulator/*`, `scripts/requirements-simulator.txt`, `scripts/test_simulator.py`)
- [x] Create read-only SQL invariant audit (`scripts/sql/verify-dispatch-invariants.sql`) and `scripts/check_contracts.py` (15/15 endpoints)
- [x] Run `.\mvnw.cmd -B clean verify` (`41` unit + `58` ITs = `99/99` passed) and `5/5` simulator unit tests
- [x] Execute `check_contracts.py`, `smoke`, `saturation` (clean), `standard` (200/200), and `evaluation` (300/300 / 120s) — all `PASS`, `db_audit=PASS`, `0` errors
- [x] Fix official `M1`–`M7`/`G1`/`G2`/`Bonus` mapping in `README.md`/`TASKS.md`, write `docs/PERFORMANCE.md`, and extend `.github/workflows/ci.yml` with isolated smoke/contract job
- [x] Commit, push to `origin main` (`902c421`), and verify GitHub Actions CI run ([52095673073](https://github.com/VIVEK9902/tomato-live/actions/runs/52095673073), `success`)

## Phase 12A Checklist
- [x] Scaffold `frontend/` via `npm create vite@latest frontend -- --template react-ts` (default CSS and landing page preserved; Tailwind and shadcn/ui NOT installed)
- [x] Install approved dependencies (`react-router-dom`, `axios`, `@tanstack/react-query`, `zustand`, `lucide-react`, `recharts`, `leaflet`, `react-leaflet`, `@types/leaflet`)
- [x] Create 14 feature-oriented directories under `frontend/src/`, add `frontend/.env.example`, and update `.gitignore`
- [x] Add `frontend-verify` Node 22 job (`npm ci`, `npm run lint`, `npm run build`) to `.github/workflows/ci.yml`
- [x] Verify `npm run lint` (`oxlint`, 0 warnings/errors), `vite build` (`361ms`), and `npm run dev` (`http://localhost:5173` HTTP `200`, `id="root"`); local `tsc -b` blocked only by throttled `@typescript/typescript-win32-x64@7.1.2` download (~8 KB/s) — full `tsc -b && vite build` verified in Linux CI
- [x] Commit, push to `origin main` (`c137feba`), and verify GitHub Actions CI run ([52128435778](https://github.com/VIVEK9902/tomato-live/actions/runs/52128435778), `success`)
- [x] Manual Tailwind CSS configuration by owner (Vivek Kumar)

## Phase 12B Checklist
- [x] Verify owner's manual Tailwind CSS v4 setup (`tailwindcss@^4.3.5`, `@tailwindcss/vite@^4.3.5`, single plugin in `vite.config.ts`, single `@import "tailwindcss";` in `src/index.css` loaded by `src/main.tsx`) and leave it unchanged
- [x] Audit `frontend/package-lock.json` diff (Tailwind v4 + dependencies and npm `dev` flag recalculations only)
- [x] Verify local Windows `tsc -b && vite build` (`@typescript/typescript-win32-x64` now present) and `npm run lint` (`oxlint`, 0 warnings/0 errors)
- [x] Verify emitted Tailwind utility selectors (`.flex`, `.gap-\[13px\]`, `.p-\[17px\]`, `.w-\[217px\]`) and `@media (width >= 48rem)` (`.md\:w-\[317px\]`) on Vite dev (`/src/index.css?direct`) and production preview (`/assets/index-DN9rMEba.css`) using a temporary reversible probe
- [ ] Real browser computed-style & console checks at `390px` and `1440px` — **unverified** (`chrome_devtools` MCP unavailable in session)
- [x] Remove temporary probe, confirm clean `frontend/src/App.tsx`, and rerun final `npm run lint` and `npm run build`
- [x] Document starter `frontend/src/App.css` constraints (undefined CSS variables after `index.css` replacement; cleanup deferred to dashboard phase)
- [x] Commit, push to `origin main` (`a5426cc`), and verify GitHub Actions CI run ([52133062663](https://github.com/VIVEK9902/tomato-live/actions/runs/52133062663), `success`)

## Phase 12C Checklist
- [x] Add exact-origin Spring Security CORS (`CORS_ALLOWED_ORIGINS`, `CorsProperties`, `SecurityConfig`, `application.yml`, `docker-compose.yml`, `.env.example`, no wildcards, no cookie credentials)
- [x] Add `CorsPropertiesTest` (4) and `CorsIT` (4, incl. preflight, denied origin, `401` envelope + exposed headers, cross-origin SSE)
- [x] Replace Vite starter and remove `App.css`; keep owner's `@import "tailwindcss";` + `@tailwindcss/vite`
- [x] Implement actor-isolated API clients, in-memory Zustand store (no persist/devtools), chunked UTF-8 SSE parser, monotonic/terminal tracking reducer, and session-level rider ping loop (`~5s`)
- [x] Implement routes `/`, `/customer`, `/restaurant`, `/rider`, `/admin` (separate verified `ADMIN` token), and `frontend/vercel.json`
- [x] Add 10 focused frontend unit tests (`frontend/tests/frontend.test.ts`) and run `npm test` in CI
- [x] Verify `oxlint` (`0` warnings/errors), `npm test` (`10/10`), `tsc -b && vite build`, `mvnw.cmd -B clean verify` (`45` unit + `62` IT = `107/107`), `scripts/test_simulator.py` (`5/5`), local backend container CORS update, and `14/14` live cross-origin API/payment/dispatch/SSE/ETA/reconnect/cancel checks
- [ ] Interactive real-browser walkthrough (`390px`/`768px`/`1440px`) — **unverified** (`chrome_devtools` MCP unavailable in session)
- [x] Document Vercel SPA config, CORS, terminal payment prerequisite, and limitations in `docs/DEPLOYMENT.md`, `README.md`, and `TASKS.md`
- [x] Commit, push to `origin main` (`ec61d6d`), and verify GitHub Actions CI run ([52137867053](https://github.com/VIVEK9902/tomato-live/actions/runs/52137867053), `success`)

## Phase 13 (Part A) Checklist
- [x] Apply reviewed patch (`TrackingMap.tsx` `animate: false`, `paymentCommand.ts` strict origin + `--base-url`, `CustomerPage.tsx` copy/display alignment, updated unit tests)
- [x] Deduplicate `frontend/src/index.css` (single Tailwind import, Leaflet import, theme, base block, `.leaflet-container`)
- [x] Enforce strict `VITE_API_BASE_URL` origin validation (`resolveApiConfig` blocks silent localhost fallback in production builds and rejects `/api`, paths, credentials, queries, fragments)
- [x] Add cancellable bounded `GET /actuator/health` readiness check (`waitForBackendHealth`) on explicit **Start delivery demo** click (zero write retries, no background keep-alive)
- [x] Add focused tests for `resolveApiConfig` and `waitForBackendHealth`
- [x] Update `README.md`, `TASKS.md`, and `docs/DEPLOYMENT.md` (in-memory session reload, **Start demo pings**, 60s offline rule, evaluator walkthrough, Render + Neon + Vercel ₹0 checklist)
- [x] Run `npm run lint`, `npm test` (`13/13`), `npm run build` (unset, `https://tomato-placeholder.invalid`, and `http://localhost:9090`), and Playwright Chromium checks at `390px`/`768px`/`1440px` (`0` page errors, tile-abort fallback/unmount clean, ETA `668s → 629s`, cancel, admin guard, logout, reload clear)
- [ ] Commit, push to `origin main`, and verify GitHub Actions CI run
