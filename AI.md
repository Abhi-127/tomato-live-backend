# AI Usage & Engineering Judgment Log

This document records where AI tools assisted during the build of **Tomato Live**, what I verified or debugged myself, and where I deliberately kept strict deterministic engineering controls instead of relying on AI.

## 1. Where AI Helped
- **Architecture & Incremental Planning:** Broke the backend specification into 8 incremental milestones (schema & infra, auth & eval hooks, orders & idempotency, HMAC webhooks, Redis GEO + concurrent dispatch, SSE tracking + grounded AI support, concurrency simulator, and Docker deployment).
- **Boilerplate Acceleration:** Drafted initial JPA entities, Spring Security JWT filter wiring, Flyway SQL migrations, Swagger/OpenAPI setup, and the standalone Java concurrency simulator (`scripts/Simulator.java`).
- **Debugging Bottlenecks:** Helped analyze load-test throughput logs when 300 concurrent orders initially caused socket drops and slow dispatch saturation.

## 2. Where I Verified, Caught Issues & Fixed Them
- **Spring Boot 4.2.1 Ecosystem Compatibility:** Initial boilerplate assumed Spring Boot 3 / Jackson 2 (`com.fasterxml.jackson`) and SpringDoc `2.8.6`. Verified actual runtime compatibility and upgraded to **SpringDoc `3.3.1`** and **Jackson 3 (`tools.jackson.databind.ObjectMapper`)**, and removed a duplicate Flyway PostgreSQL dependency in `pom.xml`.
- **Local Environment Port Conflicts:** Local PostgreSQL and an existing service on Windows conflicted with ports `5432` and `8080`, causing authentication failures during startup. Remapped Docker Compose Postgres to `5433:5432` and configured `server.port: ${PORT:8081}`.
- **Load-Test Bottleneck Tuning (267/300 -> 300/300 in 76s):** Under the 100-rider / 300-order burst simulator, default Tomcat/Hikari limits and small dispatch batch sizes (`30` orders, GEO candidate cap `50`) caused socket errors and incomplete delivery within 60s. Tuned Tomcat (`accept-count: 500`, `max-connections: 2000`), Hikari (`maximum-pool-size: 25`), GEO search limit (`150`), and `DispatchWorker` batch size (`100` every `100ms`), then verified **300/300 delivered in 76s with 0 double assignments** on a fresh Docker volume reset.
- **Linux Cloud Build Permission Fix:** Caught the Windows-to-Linux `mvnw` executable permission trap and added `RUN chmod +x mvnw` inside the `Dockerfile`.

## 3. Where I Did NOT Rely on AI (Deterministic Guarantees)
- **Concurrency & Double-Assignment Safety:** Never trusted application-level checks alone. Enforced database-level invariants (`CHECK (active_orders >= 0 AND active_orders <= capacity)` and partial unique index `uq_offers_single_accepted`) plus a strict deadlock-free `PESSIMISTIC_WRITE` lock order (`Order -> Rider -> Offer`).
- **Webhook Security:** Verified raw request bytes directly with constant-time HMAC-SHA256 comparison (`MessageDigest.isEqual`) and a ±300s replay window, plus DB-backed event deduplication.
- **Grounded Support Answers:** Restricted `POST /api/support/ask` to real database and Redis tool lookups with a deterministic fallback so the system never hallucinates order statuses or ETAs.