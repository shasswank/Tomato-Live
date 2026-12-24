# Tomato-Live Project Status

**Last Updated:** 2026-12-24  
**Base Commit:** `2b9bab1` on `main` (local changes uncommitted, awaiting user approval)

## Completed & Verified

### Core Modules (M1–M6)
- **M1 — Auth & Roles:** Stateless HS256 JWT (Nimbus via `oauth2-resource-server`), BCrypt, `CUSTOMER`/`RESTAURANT`/`RIDER`/`ADMIN`, `/api/auth/{register,login,me}`, JSON `401`/`403` error handlers.
- **M2 — Orders:** State machine (`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`, `CANCELLED`), race-safe `Idempotency-Key`, `@Version` optimistic locking, ownership & transition RBAC, payment gate before `ACCEPTED`, and `active_orders` decrement on `DELIVERED`.
- **M3 — Rider Location & Heartbeat:** `POST /api/riders/{id}/location`, `POST /api/riders/{id}/heartbeat`, Redis GEO (`riders:geo` in `(lng, lat)` order) + 60s TTL heartbeat (`rider:heartbeat:{id}`), batched `MGET`, lazy `ZREM` pruning, structured candidate rejection diagnostics.
- **M4 — Async Dispatch:** Transactional outbox (`outbox_events`, `MAX_RETRIES = 5` → `FAILED`), RabbitMQ `ORDER_READY` consumer, **`30s` offer timeout preserved** (`DispatchService.OFFER_TIMEOUT_SECONDS = 30`), `DispatchOfferExpiryService` + UTC timestamp normalization on `DispatchOffer`, `GET /api/riders/{id}/offers`, `POST /api/riders/{id}/offers/{offerId}/accept`, structured pickup/radius diagnostics.
- **M5 — Real-Time Tracking & ETA:** `GET /api/orders/{id}/track` (`text/event-stream` SSE), `TrackingService` (`ConcurrentHashMap` + `CopyOnWriteArraySet` with `onCompletion`/`onTimeout`/`onError` cleanup and terminal auto-close on `DELIVERED`/`CANCELLED`), `EtaCalculator` (Haversine distance + 25 km/h city speed; ETA to restaurant on `READY`, `null` after `PICKED_UP` until delivery coords are stored), `AFTER_COMMIT` events (`OrderTrackingChangedEvent`, `RiderLocationUpdatedEvent`), `DispatcherType.ASYNC` permitted in `SecurityConfig`.
- **M6 — Payment Webhook:** `POST /api/payments/webhook` raw-body `HMAC-SHA256`, ±300s replay window, constant-time `MessageDigest.isEqual`, atomic idempotent `payment_events` (insert-first).
- **Supporting APIs:** `PUT/GET /api/restaurants/{userId}/location` (owner/admin RBAC, `404` via `ResourceNotFoundException`) and env-flagged `POST /api/eval/actors` (`app.eval.enabled=true`).

### QA Stabilization — Phase 1 (Concurrency Fixes)
- **`RiderOfferService.acceptOffer()`:** Injected `EntityManager` and added `entityManager.refresh(offer)` immediately after acquiring `Order → Rider` pessimistic locks (re-checking `riderId` and `orderId`) to eliminate the stale `PENDING` offer race against concurrent expiry/acceptance.
- **`OrderService.updateOrderStatus()`:** Switched to `orderRepository.findByIdForUpdate(orderId)` for consistent `Order → Rider` locking; all authorization, transition, payment-gate, capacity-release, outbox, and tracking rules preserved.
- **`GlobalExceptionHandler`:** Mapped `ObjectOptimisticLockingFailureException` and `OptimisticLockException` to HTTP `409 Conflict` (`"Resource was modified concurrently. Please retry."`) instead of `500`.

### QA Stabilization — Phase 2 (Reliability Hardening)
- **Outbox `FOR UPDATE SKIP LOCKED`:** Added native query `OutboxEventRepository.findTop50PendingForUpdateSkipLocked()` and wrapped claim/publish/retry updates in `TransactionTemplate` inside `OutboxPublisherService` (prevents duplicate concurrent claiming while preserving `MAX_RETRIES = 5` → `FAILED`).
- **Offer Expiry Transaction Separation:** `DispatchOfferExpiryService` commits `EXPIRED` in its own transaction (`expireOffer`) before invoking `dispatchService.createNextOffer(orderId)` in a separate `try/catch`, preventing dispatch errors from rolling back expired offers into infinite retry loops.
- **Payment Validation & Cancelled-Order Protection:**
  - `PaymentWebhookService.parseAndValidate()` enforces `NUMERIC(10,2)` bounds (positive, max 8 integer digits via `precision() - scale()`, max 2 fractional digits via `max(scale(), 0)`).
  - `OrderService.markPaymentSucceeded()` locks via `findByIdForUpdate(orderId)` and rejects `OrderStatus.CANCELLED` with `IllegalStateException` (`409 Conflict`, rolling back `payment_events`).
- **RabbitMQ Dead-Letter Handling:** Declared durable `tomato.dispatch.dlx`, `tomato.dispatch.dlq`, and binding `order.ready.dead` in `RabbitMQConfig` (without altering existing `tomato.dispatch.queue` args). `OrderReadyConsumer` routes malformed, non-object, or invalid-`orderId` messages to `tomato.dispatch.dlx` with `x-dead-letter-reason` and throws `AmqpRejectAndDontRequeueException`.
- **Environment & Config Consistency:** Root `.env` preserved untouched and gitignored. Updated `.env.example` with all required `TOMATO_*` variable names (safe placeholders only). Aligned `docker-compose.yml` to `TOMATO_RABBITMQ_USERNAME` / `TOMATO_RABBITMQ_PASSWORD` with no hardcoded defaults and removed `:guest` fallbacks from `application.properties` (`docker compose config --quiet` exited `0`).

### Root Cause Resolved (Orders 18–21)
- Verified via PostgreSQL + Redis that restaurant `23` is in Lucknow (`26.8467, 80.9462`) while riders `9` and `10` are in Kanpur (`26.4499, 80.3319` / `26.4505, 80.3325`) — **~75.3 km apart**, outside the `5.0 km` radius. Existing DB rows were not mutated.

### Latest Actual Test Results
- **Phase 1 (`mvn -o verify`):** `BUILD SUCCESS` — **145/145 passed** (`0` failed, `0` errors, `0` skipped)
- **Phase 2 (`mvn -o verify`):** `BUILD SUCCESS` — **148/148 passed** (`0` failed, `0` errors, `0` skipped) + JAR repackaged
- **Phase 2 (`mvn -o test "-Dtest=DispatchEndToEndIT"`):** `BUILD SUCCESS` — **7/7 passed** (`0` failed, `0` errors, `0` skipped; covers full lifecycle + capacity release, expiry fallback, out-of-radius mismatch, 4-thread simultaneous `acceptOffer`, concurrent accept vs expiry, mutually exclusive `ACCEPTED -> READY` vs `CANCELLED`, and real PostgreSQL `FOR UPDATE SKIP LOCKED`)
- **Note:** `pom.xml` has no `maven-failsafe-plugin`, so `DispatchEndToEndIT` (`*IT.java`) runs separately via `-Dtest=DispatchEndToEndIT` and is not included in `mvn verify`.

### Documentation Present
- `AGENTS.md`, `README.md`, `docs/ARCHITECTURE.md`, `docs/API.md`, `docs/TESTING.md`, `docs/DECISIONS.md`, `docs/PROJECT_STATUS.md`.

## Pending / Remaining Roadmap
- [ ] **Phase 3 QA — Live SSE & Webhook E2E Verification:** End-to-end HTTP/SSE test confirming Jackson 3 `snake_case` JSON serialization (`order_id`, `eta_minutes`, `distance_km`, `rider_online`), live location push, terminal close on `DELIVERED`/`CANCELLED`, and real concurrent duplicate payment webhook delivery against PostgreSQL.
- [ ] **Phase 3 QA — Redis/DB Rollback Consistency:** Avoid writing Redis GEO/heartbeat before PostgreSQL commit in `RiderService.updateLocation()` and `ActorCreationService.createActors()` (or publish after commit).
- [ ] **Phase 3 QA — Build & Test Integration:** Optionally add `maven-failsafe-plugin` (or Maven profile) so `*IT.java` execution is documented/automated separately from fast unit tests.
- [ ] **Docs Sync:** Update `AGENTS.md`, `docs/ARCHITECTURE.md` (add `tracking` module and `AFTER_COMMIT` SSE flow), `docs/API.md`, and `docs/TESTING.md` (Phase 2 test counts, DLQ behavior, and `*IT.java` note).
- [ ] **OpenAPI Documentation:** Add Springdoc OpenAPI UI at `/docs` (routes already permitted in `SecurityConfig`).
- [ ] **M7 — AI Support Assistant:** Implement `POST /api/support/ask` with backend tool calls and delay reason classification.
- [ ] **Delivery Coordinates (Optional M5 Enhancement):** Add `delivery_lat`/`delivery_lng` to compute post-pickup (`PICKED_UP -> DELIVERED`) ETA.
- [ ] **Rider Offer Rejection (Optional):** Expose `POST /api/riders/{id}/offers/{offerId}/reject` (`DispatchOffer.reject()` already exists).
- [ ] **Jackson Unification (Tech Debt):** Migrate `OrderReadyConsumer`, `OutboxPublisherService`, and `JacksonConfig` from Jackson 2 to Jackson 3.
- [ ] **Manual Local Data Alignment (Optional):** Update restaurant `23` pickup coordinates via `PUT /api/restaurants/23/location` if re-testing manually with Kanpur riders `9` and `10`.
- [ ] **Deployment:** Add `Dockerfile`, production hosting config, and ensure `TOMATO_EVAL_ENABLED=false` in non-evaluation environments.
- [ ] **Git:** Review and approve local commit(s) before committing/pushing.
