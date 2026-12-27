# Tomato Live — Order Dispatch & Live Tracking Backend

A high-concurrency food delivery backend for real-time order lifecycle management, zero-double-assignment rider dispatch, live SSE tracking with updating ETA, verified payment webhooks, and grounded AI customer support.

Built with **Java 21**, **Spring Boot 4.2.1**, **PostgreSQL 16**, **Redis 7**, and **Flyway**.

## Live Deployment
- **Live Base URL:** `<DEPLOY_KE_BAAD_YAHAN_DALNA>`
- **Interactive API Docs (Swagger / OpenAPI):** `<DEPLOY_KE_BAAD_YAHAN_DALNA>/docs`
- **AI Usage & Judgment Log:** See [`AI.md`](./AI.md)

## Architecture Overview

```
Client / Simulator / Webhook
        │
        ▼
Spring Boot 4 API (Virtual Threads + JWT Auth + Redis RateLimitFilter)
        │
        ├──► PostgreSQL 16 (Flyway V1__init.sql)
        │      • actors (CHECK: 0 <= active_orders <= capacity)
        │      • orders (strict state machine + payment_status)
        │      • idempotency_keys (SHA-256 request hash deduplication)
        │      • offers (partial unique index: uq_offers_single_accepted)
        │      • webhook_events (idempotent webhook replay log)
        │
        └──► Redis 7
               • GEO + ZSET (riders:last_seen) for 5s location pings & 60s offline eviction
               • List (dispatch:queue) for async non-blocking order dispatch
               • Pub/Sub (order:track:<id>) for real-time SSE tracking fan-out
               • Fixed-window counters for API rate limiting
```

## Core Design Decisions

1. **Zero Double Assignment Under Parallel Dispatch**
    - Dispatch never runs inside the HTTP request thread. When an order becomes `READY`, an `afterCommit` hook pushes it to Redis `dispatch:queue`, where `DispatchWorker` consumes batches (`100` orders / `100ms` tick).
    - `POST /api/riders/{id}/offers/{offerId}/accept` acquires `PESSIMISTIC_WRITE` row locks in a strict deadlock-free order: **`Order -> Rider -> Offer`**.
    - Even if two threads race, PostgreSQL enforces hard invariants: a partial unique index (`uq_offers_single_accepted`) allows at most one `ACCEPTED` offer per order, and a table `CHECK` constraint guarantees `active_orders >= 0 AND active_orders <= capacity`.
    - Unaccepted offers expire after **30 seconds**; a scheduled sweeper marks them `EXPIRED` and requeues the order to the next nearest available rider. Late accepts after 30s are rejected cleanly.

2. **High-Frequency Rider Location Store (5s Pings)**
    - `POST /api/riders/{id}/location` writes directly to **Redis GEO** and updates a **`riders:last_seen` ZSET** in O(log N) memory operations—avoiding PostgreSQL write amplification.
    - A background reaper runs every 10 seconds to evict riders silent for >60 seconds from the active GEO set.

3. **Real-Time Tracking & Live ETA (SSE)**
    - `GET /api/orders/{id}/track` opens a Server-Sent Events stream, immediately emits the current order snapshot, and subscribes via `SseHub` to Redis Pub/Sub (`order:track:<id>`).
    - Whenever order status changes or the assigned rider sends a new location ping, updated coordinates and Haversine ETA are pushed live. Emitters are cleaned up on completion, timeout, or error.

4. **Strict State Machine, Idempotency & Payment Webhooks**
    - Enforces `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED` (with role checks and valid cancellation rules).
    - `POST /api/orders` requires an `Idempotency-Key` header and hashes the request payload with SHA-256 to safely replay identical retries and reject mismatched payloads.
    - Restaurants cannot `ACCEPT` an order until `payment_status` is `PAID` (`409 Conflict`).
    - `POST /api/payments/webhook` verifies `X-Signature: t=<unix>,v1=<hex HMAC-SHA256>` over the raw request body using constant-time comparison (`MessageDigest.isEqual`), enforces a ±300s replay window, and deduplicates events via `webhook_events`.

5. **Grounded AI Support & Delay Classification**
    - `POST /api/support/ask` queries live PostgreSQL and Redis state (order status, payment status, assigned rider, active offer, delay classification) before answering—never fabricating status.
    - Uses Gemini 2.5 Flash via `RestClient` when `GEMINI_API_KEY` is configured, with a deterministic grounded fallback when running without an external API key.

6. **Bonus — Redis Rate Limiting**
    - `RateLimitFilter` enforces a Redis 60-second fixed-window rate limit (default `600` req/min), exempting `/api/eval/**`, `/api/payments/webhook`, and `/docs`.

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

All errors follow a single consistent JSON envelope: `{"error": {"code": "...", "message": "..."}}`.

## Concurrency & End-to-End Verification

Verified on a clean Docker database + Redis slate using `scripts/Simulator.java` (**100 concurrent riders, 300 orders**):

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

## Running Locally

### Prerequisites
- Docker & Docker Compose
- JDK 21+ (uses Maven Wrapper `./mvnw` / `.\mvnw.cmd`)

### Start Dependencies & App
```bash
docker compose up -d
./mvnw spring-boot:run
```
*(On Windows PowerShell, use `.\mvnw.cmd spring-boot:run`.)*

### Run the Concurrency Simulator
```bash
java scripts/Simulator.java http://localhost:8081 100 300
```

## Environment Variables

| Variable | Description | Example / Default |
| :--- | :--- | :--- |
| `PORT` | HTTP server port | `8081` (auto-injected on cloud) |
| `DATABASE_URL` | PostgreSQL JDBC URL | `jdbc:postgresql://localhost:5433/tomato` |
| `DATABASE_USERNAME` | PostgreSQL username | `tomato` |
| `DATABASE_PASSWORD` | PostgreSQL password | `tomato` |
| `REDIS_URL` | Redis connection URI | `redis://localhost:6379` |
| `JWT_SECRET` | HS256 signing key (32+ chars) | Required in production |
| `WEBHOOK_SECRET` | Payment webhook HMAC secret | `whsec_aiopen_r2_test` |
| `ENABLE_EVAL_HOOKS` | Enables `POST /api/eval/actors` | `true` |
| `GEMINI_API_KEY` | Optional Gemini API key for AI support | Optional (falls back cleanly) |