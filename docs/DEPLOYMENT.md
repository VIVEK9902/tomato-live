# Tomato Live — Deployment Guide (Railway)

> **Status:** Prepared and **locally container-verified** in Phase 02 (`tomato-live:local`, `389MB`, non-root `tomato`, graceful shutdown, dynamic `PORT=9091`, Flyway persistence across restarts). Cloud provisioning and public HTTPS smoke tests remain **pending** until the owner authenticates and configures the Railway project. Never commit credentials, tokens, or payment secrets to Git.

## Target Architecture
- **Railway Project:** `tomato-live`
- **Services:**
  1. `backend` — Spring Boot API built from the root `Dockerfile`, exposed via a public HTTPS domain
  2. `postgres` — Managed PostgreSQL 16 (private network only — **do not** expose publicly)
  3. `redis` — Managed Redis 7 (private network only — **do not** expose publicly)
- **Public health check:** `GET /actuator/health` (returns `{"status":"UP"}` with no internal details)
- **Public docs:** `GET /docs` (relative `302` to `/swagger-ui/index.html`; `https://` OpenAPI server URL and HSTS enabled via `forward-headers-strategy: framework`)

## Step-by-Step Setup

### 1. Create the Railway Project
1. Sign in to [Railway](https://railway.com) and click **New Project** → **Empty Project**.
2. Name the project `tomato-live`.

### 2. Provision PostgreSQL and Redis (Private Network Only)
1. Click **+ New** → **Database** → **Add PostgreSQL**.
2. Click **+ New** → **Database** → **Add Redis**.
3. Keep public networking **disabled** for both databases. Only internal Railway private hostnames should be used.

### 3. Connect the GitHub Repository (`backend` Service)
1. Click **+ New** → **GitHub Repo** → select `VIVEK9902/tomato-live` (branch `main`).
2. Open **Settings** for the `backend` service:
   - **Root Directory:** `/` (repository root — **required**, because `Dockerfile` copies `backend/...`)
   - **Builder:** `Dockerfile`
   - **Dockerfile Path:** `Dockerfile`
   - **Healthcheck Path:** `/actuator/health`
   - **Healthcheck Timeout:** `60` seconds
   - **Restart Policy:** `ON_FAILURE`
   - **Wait for CI:** Enable **Check Suites / Wait for CI** so Railway deploys from `main` only after the GitHub Actions `CI` workflow succeeds.

### 4. Configure Environment Variables on `backend`
Set these under **Variables** in the Railway dashboard (using placeholders below — reference Railway's private service variables, never paste secrets into chat or Git):

| Variable | Value / Railway Mapping | Notes |
|---|---|---|
| `PORT` | *(injected automatically by Railway)* | Spring binds `0.0.0.0:${PORT}` |
| `SPRING_PROFILES_ACTIVE` | `default` | Keep consistent unless a `prod` profile is added |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://${{Postgres.PGHOST}}:${{Postgres.PGPORT}}/${{Postgres.PGDATABASE}}?sslmode=disable` | **Important:** Use `jdbc:postgresql://...` — Railway's raw `DATABASE_URL` (`postgresql://...`) is **not** a valid JDBC URL. Use `sslmode=require` if TLS is enabled on the target Postgres host. |
| `POSTGRES_USER` | `${{Postgres.PGUSER}}` | Mapped from private Postgres service |
| `POSTGRES_PASSWORD` | `${{Postgres.PGPASSWORD}}` | Mapped from private Postgres service |
| `REDIS_URL` | `${{Redis.REDIS_URL}}` | Private `redis://default:<password>@<host>:6379` (supports `rediss://` for TLS) |
| `DB_POOL_MAX_SIZE` | `10` | Appropriate for small managed Postgres tiers |
| `DB_POOL_MIN_IDLE` | `2` | Keeps warm connections low |
| `EVAL_ENABLED` | `true` *(for assessment)* | Keep `false` on non-eval environments; set `true` for the assessment deployment (`POST /api/eval/actors` is now live as of Phase 03) |
| `EVAL_MAX_RIDERS` / `EVAL_MAX_RESTAURANTS` / `EVAL_MAX_CUSTOMERS` | `500` / `100` / `1000` | Optional upper bounds for `POST /api/eval/actors` |
| `EVAL_MAX_TOTAL_ACTORS` / `EVAL_MAX_RIDER_CAPACITY` | `1500` / `50` | Optional batch total & capacity bounds |
| `JWT_SECRET` | `<base64 of 32+ random bytes>` | **Required** at startup (HS256; e.g. `openssl rand -base64 32`). App fails fast if missing, non-Base64, or `<32` decoded bytes |
| `JWT_ISSUER` | `tomato-live` | JWT issuer claim |
| `JWT_AUDIENCE` | `tomato-live-api` | JWT audience claim |
| `JWT_TTL_SECONDS` | `86400` | Issued actor token lifetime (seconds) |
| `CORS_ALLOWED_ORIGINS` | `<exact frontend origin(s)>` | Comma-separated exact `http`/`https` browser origins (e.g., `https://<app>.vercel.app`). Wildcards, paths, queries, and credentials are rejected |
| `PAYMENT_WEBHOOK_SECRET` | `<exact evaluator secret>` | **Required** at startup (must be distinct from `JWT_SECRET`). Set privately in Railway Variables only — never commit or paste in chat |
| `PAYMENT_WEBHOOK_TOLERANCE_SECONDS` | `300` | Replay timestamp skew tolerance (seconds, max `3600`) |
| `DISPATCH_SEARCH_RADIUS_KM` | `5.0` | Rider GEO search radius default (Phase 06+) |
| `RIDER_OFFLINE_SECONDS` | `60` | Rider silence cutoff in seconds (`>=60s` offline) |
| `RIDER_CLEANUP_INTERVAL_MS` / `RIDER_CLEANUP_BATCH_SIZE` | `10000` / `200` | Bounded stale GEO cleanup sweep cadence & batch size |
| `RIDER_SNAPSHOT_TTL_SECONDS` / `RIDER_CLEANUP_ENABLED` | `180` / `true` | Snapshot hash TTL and cleanup toggle |
| `DISPATCH_ENABLED` / `DISPATCH_POLL_INTERVAL_MS` / `DISPATCH_BATCH_SIZE` | `true` / `250` / `10` | Durable PostgreSQL dispatch queue worker |
| `DISPATCH_WORKER_THREADS` / `DISPATCH_LEASE_SECONDS` | `4` / `10` | Bounded worker pool & recoverable claim lease |
| `DISPATCH_BACKOFF_MIN_MS` / `DISPATCH_BACKOFF_MAX_MS` / `DISPATCH_ROUND_COOLDOWN_MS` | `1000` / `15000` / `5000` | Capped retry backoff and round cooldown |
| `OFFER_TTL_SECONDS` | `30` | Hard offer acceptance deadline (PostgreSQL `clock_timestamp()`) |
| `SSE_ASYNC_TIMEOUT_MS` | `1800000` | Max SSE stream lifetime in ms (30 min; bounded by remaining JWT lifetime) |
| `SSE_HEARTBEAT_INTERVAL_MS` / `SSE_RECONCILE_INTERVAL_MS` | `15000` / `10000` | SSE `: heartbeat` comment interval and offline/JWT/deactivation sweep (ms) |
| `SSE_MAX_SUBSCRIBERS_TOTAL` / `SSE_MAX_SUBSCRIBERS_PER_ORDER` | `1000` / `10` | Bounded registry limits (`503` / `429` when exceeded) |
| `SSE_DELIVERY_THREADS` / `SSE_DELIVERY_QUEUE_CAPACITY` | `4` / `256` | Bounded outbound SSE delivery executor |
| `ETA_AVERAGE_SPEED_KMPH` / `ETA_ROAD_DISTANCE_FACTOR` / `ETA_PICKUP_HANDLING_SECONDS` | `25.0` / `1.25` / `90` | Shared Haversine ETA model parameters |
| `AI_ENABLED` / `AI_PROVIDER` / `AI_MODEL` | `true` *(eval)* / `groq` / `openai/gpt-oss-20b` | Set `AI_ENABLED=false` in CI/non-AI envs; `FALLBACK` always stays operational |
| `AI_BASE_URL` | `https://api.groq.com/openai/v1` | OpenAI-compatible Groq Chat Completions base URL |
| `GROQ_API_KEY` | `<private Groq API key>` | Set privately in Railway Variables only — never commit, log, or pass as Docker build arg |
| `AI_CONNECT_TIMEOUT_MS` / `AI_READ_TIMEOUT_MS` / `AI_MAX_COMPLETION_TOKENS` | `3000` / `10000` / `512` | Bounded provider timeouts and completion token cap |
| `AI_MAX_PROVIDER_CALLS_PER_QUESTION` / `AI_FALLBACK_ENABLED` | `2` / `true` | Provider call ceiling and deterministic fallback toggle |
| `AI_PROVIDER_MAX_REQUESTS_PER_MINUTE` / `AI_PROVIDER_DAILY_BUDGET` / `SUPPORT_REQUESTS_PER_MINUTE` | `8` / `80` / `10` | Redis fixed-window quota guards (app-local estimate; daily resets `00:00 UTC`) |
| `PAYMENT_WAIT_THRESHOLD_SECONDS` / `RESTAURANT_ACCEPTANCE_THRESHOLD_SECONDS` / `PREPARATION_THRESHOLD_SECONDS` | `300` / `180` / `1200` | Configurable delay SLA assumptions (s) |
| `DISPATCH_DELAY_THRESHOLD_SECONDS` / `PICKUP_DELAY_THRESHOLD_SECONDS` / `IN_TRANSIT_DELAY_THRESHOLD_SECONDS` | `120` / `600` / `1800` | Configurable delay SLA assumptions (s) |
| `DELAY_ADMIN_MAX_SCAN_LIMIT` | `500` | Bounded active-order scan ceiling for `GET /api/admin/delays` |

> **Why not `DATABASE_URL` directly?** Spring Boot JDBC requires `jdbc:postgresql://host:port/db` and separate user/password properties. Railway's `DATABASE_URL` uses `postgresql://user:pass@host:port/db`, which causes driver startup failures if assigned directly to `SPRING_DATASOURCE_URL`.

### 5. Generate Public HTTPS Domain
1. Open `backend` → **Settings** → **Networking** → **Generate Domain**.
2. Railway exposes an HTTPS URL such as `https://<service>.up.railway.app` mapped to the container's dynamic `PORT`.

### 6. Verify Live Deployment
After the first green deployment:
```powershell
$BASE = "https://<your-railway-domain>"
curl.exe -s "$BASE/"
curl.exe -s -w "`nHTTP:%{http_code}`n" "$BASE/actuator/health"
curl.exe -s -o NUL -w "%{http_code} -> %{redirect_url}`n" "$BASE/docs"
curl.exe -s "$BASE/v3/api-docs" | ConvertFrom-Json | Select-Object openapi, @{n='title';e={$_.info.title}}
curl.exe -s -w "`nHTTP:%{http_code}`n" "$BASE/api/orders/123"
```
Confirm:
- `/` returns `200` with `docs_url: "/docs"`
- `/actuator/health` returns `200` `{"status":"UP"}` (no internal details)
- `/docs` redirects via `https://` to Swagger UI and loads assets
- `/v3/api-docs` returns valid OpenAPI JSON
- `/api/orders/123` returns `401` JSON envelope
- Restarting `backend` preserves `flyway_schema_history` (`1` row in Phase 01–02)

### 7. Troubleshooting
- **Build fails with `COPY backend/mvnw: not found`:** Service Root Directory is set to `backend` instead of `/`. Set Root Directory to `/`.
- **PostgreSQL connection refused or URL error:** Check that `SPRING_DATASOURCE_URL` starts with `jdbc:postgresql://` and uses Railway private variables (`PGHOST`, `PGPORT`, `PGDATABASE`).
- **Redis auth or TLS failure:** Verify `REDIS_URL` uses `${{Redis.REDIS_URL}}` (including credentials) and `rediss://` if your provider enforces TLS.
- **Healthcheck timeout:** Confirm the app binds `0.0.0.0:${PORT}` and that both Postgres and Redis services are running inside the same project network.
- **SSE live tracking demo (`GET /api/orders/{id}/track`, Phase 09):** The endpoint emits `Cache-Control: no-cache, no-transform` and `X-Accel-Buffering: no` to disable proxy/Nginx buffering. Note that SSE subscriptions live in-process (single-instance deployment); multi-replica scaling requires cross-instance fan-out (e.g., Redis Pub/Sub).
  ```powershell
  curl.exe -N -H "Authorization: Bearer $env:CUSTOMER_JWT" -H "Accept: text/event-stream" "$BASE/api/orders/<ORDER_UUID>/track"
  ```
- **Groq AI support (`POST /api/support/ask`, Phase 10):** Configure `AI_ENABLED=true` and `GROQ_API_KEY` strictly in Railway Variables (never in Dockerfile `ARG` or Git). Application-level Redis budgets (`AI_PROVIDER_MAX_REQUESTS_PER_MINUTE`, `AI_PROVIDER_DAILY_BUDGET`) protect this app's allowance only and do not measure unrelated account usage; `mode: "FALLBACK"` activates automatically on missing key, `429`, timeout, outage, or invalid tool response.
- **Swagger redirect uses `http://` instead of `https://`:** Confirm `server.forward-headers-strategy: framework` is active (already configured in `application.yml`).

### 8. Frontend Hosting on Vercel (Phase 12C)
No deployment has been executed yet. When ready to host the React demo frontend on Vercel:
1. Import `VIVEK9902/tomato-live` (branch `main`).
2. Configure the Vercel project:
   - **Root Directory:** `frontend`
   - **Install Command:** `npm ci`
   - **Build Command:** `npm run build`
   - **Output Directory:** `dist`
   - **SPA Routing:** `frontend/vercel.json` rewrites `/(.*)` → `/index.html` for direct deep links (`/customer`, `/restaurant`, `/rider`, `/admin`).
3. Set public browser environment variables in Vercel:
   - `VITE_API_BASE_URL=https://<your-backend-https-domain>`
   - `VITE_APP_NAME=Tomato Live`
   - Never put `GROQ_API_KEY`, `JWT_SECRET`, `PAYMENT_WEBHOOK_SECRET`, DB/Redis URLs, or issued tokens in `VITE_*` variables.
4. Set `CORS_ALLOWED_ORIGINS=https://<your-vercel-domain>` (comma-separated if you also keep `http://localhost:5173`) on the **backend** service so cross-origin `Authorization`, `Idempotency-Key`, `X-Request-Id`, `Retry-After`, and authenticated SSE calls succeed without wildcards or cookie credentials.

### 9. Evaluator Demo Walkthrough & Session Limitations (Phase 13)
- **In-memory session lifecycle:** Bearer JWTs are stored strictly in memory (never in `localStorage`, `sessionStorage`, URLs, or `VITE_*` variables). **Reloading or closing the browser tab clears all active sessions** and returns to `/`.
- **Cold starts:** Free-tier hosts may sleep after idle periods. Clicking **Start delivery demo** first runs a cancellable, bounded `GET /actuator/health` readiness check requiring `{"status":"UP"}` before sending a single `POST /api/eval/actors` (no automatic write retries, no background keep-alive traffic).
- **Rider freshness (60s rule):** The rider goes offline automatically after **60 seconds of silence**. Toggle **Start demo pings** in the header (or Rider console) before waiting for dispatch offers so pings run every `~5s` using the rider's own token even while viewing Customer or Restaurant tabs.
- **Short repeatable walkthrough:**
  1. Open `/` and click **Start delivery demo** (creates 1 customer, 1 restaurant, 1 rider capacity 2 near `16.5062, 80.6480`).
  2. Click **Start demo pings** in the header so the rider stays online.
  3. On **Customer**, place an order (`250.00` mock total). Copy the displayed command (`python scripts/send-payment.py --base-url <API_ORIGIN> --order-id <UUID> --amount 250.00`) and run it at the **repository root** with `PAYMENT_WEBHOOK_SECRET` set privately in your shell environment (a root `.env` file alone is not loaded by Python).
  4. Click **Refresh order** (or **Watch payment**) until `payment_status` becomes `PAID` (`status` remains `PLACED`).
  5. Switch to **Restaurant**, click **Accept**, then click **Mark ready** (enqueues the durable dispatch job).
  6. Switch to **Rider**, accept **Offer available** (order stays `READY`).
  7. Switch back to **Customer** and observe live SSE updates, moving rider marker, and updated ETA as pings continue.
  8. On **Rider**, click **Mark picked up**, watch live movement/ETA on **Customer**, then click **Mark delivered** (clears live rider coordinates on Customer and on reconnect).
  9. *(Optional)* On **Customer**, click a suggested prompt chip and submit **Ask support**; for **Admin** delay evidence, sign in separately via **Use existing token** on `/` with an operator-provisioned `ADMIN` JWT (`GET /api/admin/delays`).
- **Avoid public load testing:** Never run the 300-order evaluation simulator against a free public host.

### 10. Cost, Sleep, and Availability Window Notes
- Assessment requires the live service to remain accessible through **31 January 2027**.
- **Trial / Free tier risks:** Free/trial Railway plans may have credit caps, ephemeral disk resets on free plugins, or auto-sleep settings that cause cold-start latency. Disable serverless/sleep on `backend` if available and verify remaining credits/plan expiry cover through **31 January 2027** before final submission.
