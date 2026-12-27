# Tomato Live — System Architecture

## 1. High-Level Architecture Diagram

```
                 ┌──────────────────────────────────────────┐
                 │      Clients / Eval Harness / Webhook    │
                 └────────────────────┬─────────────────────┘
                                      │ HTTPS / SSE
                                      ▼
┌─────────────────────────────────────────────────────────────────────────┐
│             Spring Boot 4.2.1 API (Java 21, Virtual Threads)            │
│  ┌──────────────┐  ┌──────────────────┐  ┌───────────────────────────┐  │
│  │ RateLimit    │─►│ JwtAuthFilter    │─►│ REST & SSE Controllers    │  │
│  │ Filter(Redis)│  │ (RBAC: 4 Roles)  │  │ (Orders, Offers, Track,AI)│  │
│  └──────────────┘  └──────────────────┘  └─────────────┬─────────────┘  │
│                                                        │                │
│  ┌─────────────────────────────────────────────────────▼─────────────┐  │
│  │ Service Layer + Background Workers                                │  │
│  │ • OrderService (State Machine + SHA-256 Idempotency + afterCommit)│  │
│  │ • DispatchWorker (100ms batch queue consumer + 1s expiry sweeper) │  │
│  │ • LocationService (Redis GEO + 10s reaper evicting >60s offline)  │  │
│  │ • SseHub (Pub/Sub listener + Haversine ETA + emitter cleanup)     │  │
│  │ • SupportService (DB/Redis grounded lookups + Gemini / fallback)  │  │
│  └──────────────────────────┬───────────────────────────┬────────────┘  │
└─────────────────────────────┼───────────────────────────┼───────────────┘
                              │                           │
                              ▼                           ▼
         ┌──────────────────────────────────┐  ┌─────────────────────────┐
         │   PostgreSQL 16 (Flyway V1)      │  │        Redis 7          │
         │ • actors (capacity CHECK)        │  │ • riders:geo (GEO)      │
         │ • orders (state + payment)       │  │ • riders:last_seen(ZSET)│
         │ • idempotency_keys (SHA-256)     │  │ • dispatch:queue (LIST) │
         │ • offers (partial unique index)  │  │ • order:track:* (PubSub)│
         │ • webhook_events (replay dedup)  │  │ • ratelimit:* (Counter) │
         └──────────────────────────────────┘  └─────────────────────────┘
```

## 2. Data Model

### PostgreSQL Schema (`V1__init.sql`)
- **`actors`**: Stores `CUSTOMER`, `RESTAURANT`, `RIDER`, and `ADMIN` accounts. For riders, tracks `capacity` and `active_orders` with a database-level invariant: `CHECK (active_orders >= 0 AND active_orders <= capacity)`.
- **`orders`**: Stores `id`, `customer_id`, `restaurant_id`, `assigned_rider_id`, `status` (`PLACED`, `ACCEPTED`, `READY`, `PICKED_UP`, `DELIVERED`, `CANCELLED`), `payment_status` (`PENDING`, `PAID`), `total`, pickup/dropoff coordinates, and timestamps.
- **`idempotency_keys`**: Stores `(idempotency_key, request_hash, order_id)` so duplicate `POST /api/orders` retries return the original order while mismatched payloads with the same key are rejected.
- **`offers`**: Stores dispatch offers `(id, order_id, rider_id, status, expires_at)`. Enforces a partial unique index `uq_offers_single_accepted` on `(order_id) WHERE status = 'ACCEPTED'` so no order can ever be double-assigned.
- **`webhook_events`**: Stores processed payment webhook event IDs (`event_id` primary key) to guarantee idempotent processing of retried webhooks.

### Redis Data Structures
- **`riders:geo` (GEO)**: Latest `(lng, lat)` coordinates for active riders; supports O(log N) nearest-rider radius search.
- **`riders:last_seen` (ZSET)**: Rider ID scored by Unix timestamp; a 10-second reaper evicts riders silent for >60 seconds.
- **`dispatch:queue` (LIST)**: Non-blocking queue of `READY` order IDs pushed via `TransactionSynchronization.afterCommit`.
- **`order:track:<orderId>` (Pub/Sub)**: Real-time broadcast channel pushing order status changes, rider location pings, and updated Haversine ETAs to `SseHub`.
- **`ratelimit:<key>` (String + TTL)**: 60-second fixed-window request counters.

## 3. Key Engineering Trade-Offs

| Area | Chosen Approach | Alternative Considered | Why This Trade-Off |
| :--- | :--- | :--- | :--- |
| **Double-Assignment Prevention** | Deadlock-free `PESSIMISTIC_WRITE` lock order (`Order -> Rider -> Offer`) + DB partial unique index + `CHECK` constraint | Optimistic locking (`@Version`) only | Under 100-rider burst contention, optimistic locks cause high retry storms; ordered pessimistic locks + DB constraints guarantee 0 double assignments and zero deadlocks. |
| **5s Rider Location Writes** | Redis GEO + `riders:last_seen` ZSET in memory | PostgreSQL / PostGIS row updates | Writing 5s GPS pings to Postgres causes heavy WAL/IOPS amplification; Redis handles O(log N) in-memory updates and fast radius queries. |
| **Async Dispatch Queue** | Redis `LIST` + scheduled batch worker (`100` orders / `100ms`) | Kafka / RabbitMQ | Keeps deployment lightweight (zero extra broker) while keeping HTTP requests non-blocking; easily upgradable to Redis Streams for crash-safe consumer-group acks. |
| **Live Tracking & ETA** | Server-Sent Events (SSE) + Redis Pub/Sub + Haversine ETA | WebSockets + external routing API | Tracking is unidirectional (server → client), so SSE works cleanly over standard HTTP/proxies without WebSocket upgrade overhead, and Haversine avoids external API latency/quotas. |
| **AI Support Grounding** | Live DB + Redis lookups fed to Gemini 2.5 Flash with deterministic fallback | Pure LLM prompt or LLM-only state | Guarantees zero hallucinated order statuses/ETAs and stays 100% functional even if `GEMINI_API_KEY` is unset or rate-limited. |
| **Rate Limiting (Bonus)** | Redis 60s fixed-window filter | Token bucket / sliding window log | O(1) single-key overhead with minimal Redis memory, while exempting `/api/eval/**`, `/api/payments/webhook`, and `/docs`. |