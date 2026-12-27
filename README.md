# Tomato Live — Order Dispatch & Live Tracking Backend

A high-concurrency food delivery backend for real-time order lifecycle management, zero-double-assignment rider dispatch, live SSE tracking with updating ETAs, HMAC-verified payment webhooks, and grounded AI customer support.

Built with **Java 21**, **Spring Boot 4.2.1**, **PostgreSQL 16**, **Redis 7**, and **Flyway**.

## Live Deployment
- **Live Base URL:** [https://tomato-live-backend-ckmr.onrender.com](https://tomato-live-backend-ckmr.onrender.com)
- **Interactive API Docs (Swagger / OpenAPI):** [https://tomato-live-backend-ckmr.onrender.com/docs](https://tomato-live-backend-ckmr.onrender.com/docs)
- **Architecture & Trade-offs:** [ARCHITECTURE.md](https://github.com/Abhi-127/tomato-live-backend/blob/main/ARCHITECTURE.md)
- **Detailed AI Usage Log:** [AI.md](https://github.com/Abhi-127/tomato-live-backend/blob/main/AI.md)

## Feature Status
- [x] **M1 — API, JWT RBAC (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), Consistent Error Envelope & `/docs` OpenAPI**
- [x] **M2 — Strict Order State Machine (`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`) & SHA-256 `Idempotency-Key`**
- [x] **M3 — High-Frequency Redis GEO Location Store (5s pings) & 60s Offline Reaper**
- [x] **M4 — Async Concurrent Dispatch, 30s Offer Timeout Reassignment & Zero Double Assignment**
- [x] **M5 — Real-Time SSE Tracking (`/api/orders/{id}/track`) via Redis Pub/Sub & Live Haversine ETA**
- [x] **M6 — Raw-Body HMAC-SHA256 Payment Webhook, ±300s Replay Protection & Idempotent Processing**
- [x] **M7 — Grounded AI Support (`/api/support/ask`) & Ops Delay Classification**
- [x] **Bonus — Redis Fixed-Window Rate Limiting**

## Architecture Highlights
- **Zero Double Assignment:** Dispatch runs asynchronously via Redis `dispatch:queue` (`DispatchWorker`, `100` orders / `100ms` tick). Offer acceptance acquires `PESSIMISTIC_WRITE` row locks in a deadlock-free order (`Order -> Rider -> Offer`), backed by PostgreSQL invariants (`uq_offers_single_accepted` partial unique index and `CHECK (active_orders >= 0 AND active_orders <= capacity)`).
- **High-Frequency Rider Locations:** `POST /api/riders/{id}/location` writes to Redis GEO and `riders:last_seen` ZSET in memory; a 10s reaper evicts riders silent for >60 seconds.
- **Live SSE Tracking & ETA:** `GET /api/orders/{id}/track` streams an initial snapshot and subscribes via `SseHub` to Redis Pub/Sub (`order:track:<id>`) for live status and Haversine ETA updates.
- **Payment Security & Idempotency:** `POST /api/payments/webhook` validates `X-Signature` over raw request bytes using constant-time HMAC-SHA256 (`MessageDigest.isEqual`), rejects stale timestamps beyond ±300s, and deduplicates events in `webhook_events`.
- **Grounded AI Support:** `POST /api/support/ask` fetches live order, rider, and delay state from PostgreSQL and Redis before calling Gemini 2.5 Flash (with a deterministic grounded fallback when `GEMINI_API_KEY` is unset).

Full system diagram, schema details, and engineering trade-offs are documented in `ARCHITECTURE.md`.

## API Endpoints

| Method | Endpoint | Auth / Role | Purpose |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/eval/actors` | Env-gated (`ENABLE_EVAL_HOOKS=true`) | Seed riders, restaurants, customers & return JWTs |
| `POST` | `/api/orders` | `CUSTOMER` | Create order (requires `Idempotency-Key`) |
| `GET` | `/api/orders/{id}` | Authenticated | Fetch order details (`id`, `status`, `total`) |
| `POST` | `/api/orders/{id}/status` | `RESTAURANT` / `RIDER` / `CUSTOMER` / `ADMIN` | Advance order state machine |
| `POST` | `/api/payments/webhook` | HMAC `X-Signature` | Verify & process `payment.succeeded` idempotently |
| `POST` | `/api/riders/{id}/location` | `RIDER` | High-frequency rider GPS ping to Redis GEO |
| `GET` | `/api/riders/{id}/offers` | `RIDER` | Poll active dispatch offers |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | `RIDER` | Atomically accept a dispatch offer |
| `GET` | `/api/orders/{id}/track` | Authenticated | SSE stream of live status, rider location & ETA |
| `POST` | `/api/support/ask` | Authenticated | Grounded order support & ops delay classification |

All errors follow a single JSON envelope: `{"error": {"code": "...", "message": "..."}}`.

## Local Setup

### Prerequisites
- Docker & Docker Compose
- JDK 21+ (uses included Maven Wrapper `./mvnw` / `.\mvnw.cmd`)

### Run Locally
```bash
docker compose up -d
./mvnw spring-boot:run
```
*(On Windows PowerShell, use `.\mvnw.cmd spring-boot:run`.)*

Open Swagger UI at `http://localhost:8081/docs`.

## Environment Example
```env
PORT=8081
DATABASE_URL=jdbc:postgresql://localhost:5433/tomato
DATABASE_USERNAME=tomato
DATABASE_PASSWORD=tomato
REDIS_URL=redis://localhost:6379
JWT_SECRET=replace-with-32-char-random-secret-key
WEBHOOK_SECRET=whsec_aiopen_r2_test
ENABLE_EVAL_HOOKS=true
GEMINI_API_KEY=
```

## Test Logins (Eval Seed Hook)
When `ENABLE_EVAL_HOOKS=true`, call `POST /api/eval/actors` to generate test customers, restaurants, and riders along with ready-to-use Bearer JWTs for every role:

```bash
curl -X POST http://localhost:8081/api/eval/actors \
  -H "Content-Type: application/json" \
  -d '{"riders": 2, "restaurants": 1, "customers": 1}'
```

Pass the returned `token` in the `Authorization: Bearer <token>` header (or click **Authorize** in `/docs`).

## Concurrency & End-to-End Verification
Run the standalone concurrency simulator (`100` riders, `300` orders):

```bash
java scripts/Simulator.java http://localhost:8081 100 300
```

Verified on a clean Docker database + Redis slate:

```text
Target: http://localhost:8081 | Riders: 100 | Orders: 300
[PASS] Created actors: riders=100, restaurants=10, customers=20
[PASS] Idempotent order creation verified
[PASS] Unpaid order ACCEPT rejected (409)
[PASS] Forged webhook rejected (401)
[PASS] Signed webhook & idempotent replay verified
[PASS] Illegal state transition rejected (403)
[PASS] AI Support grounded answer verified
Created & marked READY: 300 orders in 1962 ms

=== SIMULATION SUMMARY ===
Elapsed: 76s
Orders READY: 300
Orders Assigned (unique): 300
Orders Delivered: 300
Double Assignments: 0
[ALL CHECKS PASSED]
```

## AI Usage Log
- **Where AI helped:** Milestone breakdown, initial Spring Boot / Flyway / JWT boilerplate, and analyzing concurrency load-test bottlenecks.
- **Where I verified & fixed issues:** Resolved Spring Boot 4.2.1 compatibility (upgraded to SpringDoc `3.3.1` and Jackson 3 `tools.jackson.databind.ObjectMapper`, removed duplicate Flyway dependency), fixed local Windows port conflicts (`5433` / `8081`), added `chmod +x mvnw` for Linux Docker builds, and tuned Tomcat/Hikari/GEO/dispatch batch settings to improve burst load results from `267/300` with socket drops to **`300/300` delivered in `76s` with `0` double assignments**.
- **Where I kept deterministic guarantees:** Enforced DB-level constraints (`CHECK` on rider capacity, `uq_offers_single_accepted` partial unique index), strict `Order -> Rider -> Offer` pessimistic locking, constant-time raw-body HMAC verification, and real DB/Redis tool grounding for support answers. Full log in `AI.md`.