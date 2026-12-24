# Tomato-Live Architecture

## Overview
Tomato-Live is a **modular monolith** Spring Boot backend implementing order lifecycle management, signed payment webhooks, Redis GEO proximity search with TTL-based heartbeats, and asynchronous rider dispatch via the transactional outbox pattern and RabbitMQ.

```mermaid
flowchart LR
    C[Customer] -->|POST /api/orders| O[Order Module]
    P[Payment Provider] -->|HMAC Webhook| PW[Payment Module]
    PW -->|markPaymentSucceeded| O
    R[Restaurant] -->|ACCEPTED -> READY| O
    O -->|Same DB TX| OB[(outbox_events)]
    OP[OutboxPublisherService 1s poll] -->|AMQP order.ready| RMQ[RabbitMQ]
    RMQ --> CON[OrderReadyConsumer]
    CON --> D[DispatchService]
    D -->|Pickup Coords| RL[(restaurant_locations)]
    D -->|GEOSEARCH + MGET TTL| RED[(Redis GEO & Heartbeat)]
    D -->|Filter & Exclude| DB[(PostgreSQL)]
    D -->|30s PENDING Offer| DO[(dispatch_offers)]
    EXP[DispatchOfferExpiryService 1s poll] -->|Mark EXPIRED & Retry| D
    RD[Rider] -->|Location / Heartbeat| RED
    RD -->|GET /offers, POST /accept| RO[RiderOfferService]
    RO -->|Lock Order -> Lock Rider| DB
```

## Module Responsibilities
- **`auth` & `user`**: Stateless HS256 JWT (Nimbus via `oauth2-resource-server`), BCrypt hashing, roles (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), JSON `401`/`403` error handlers.
- **`order`**: Order state machine (`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`, `CANCELLED`), `Idempotency-Key` race-safe creation, ownership & transition RBAC, payment gate before `ACCEPTED`, capacity release on `DELIVERED`.
- **`payment`**: `POST /api/payments/webhook` with raw-body `HMAC-SHA256` (`X-Signature: t=...,v1=...`), ±300s replay window, constant-time check, idempotent `payment_events`.
- **`restaurant`**: `restaurant_locations` persistence and `PUT/GET /api/restaurants/{userId}/location` for owner/admin pickup coordinates.
- **`rider`**: GPS ingestion persists coordinates in PostgreSQL and publishes a location event; an `AFTER_COMMIT` listener updates Redis GEO + the 60s heartbeat TTL best-effort. Heartbeats refresh/restore the Redis cache from the last committed GPS coordinates. Also handles eligibility filtering, offer lookup, and acceptance.
- **`dispatch`**: Transactional outbox (`outbox_events`), RabbitMQ publisher & consumer, nearest-rider offer creation (`30s` expiry), pending-offer capacity reservations, scheduled expiry & re-dispatch.
- **`support`**: Authenticated customer/admin order support. Loads the persisted order and tracking snapshot through internal data tools, classifies the current delay stage deterministically, then asks the configured OpenAI model for a concise answer grounded only in those facts.
- **`eval`**: Env-flagged `POST /api/eval/actors` (`app.eval.enabled=true`) for seeding test actors.
- **`common`**: `ErrorResponse`, `GlobalExceptionHandler`, shared exceptions.

## Concurrency & Reliability Guarantees
1. **Idempotent order creation**: `UNIQUE(idempotency_key)` + insert outside outer `@Transactional` so losing concurrent writers catch `DataIntegrityViolationException` and fetch the winner in a fresh transaction.
2. **Idempotent payment webhooks**: `payment_events` unique `event_id` inserted first inside `TransactionTemplate`; unrelated DB errors are rethrown.
3. **No lost `ORDER_READY` events**: Order status update to `READY` and `outbox_events` insert happen in the same PostgreSQL transaction. `OutboxPublisherService` caps failures at `5` retries (`status = 'FAILED'`).
4. **No double rider assignment or capacity overrun**: `DispatchService` locks the order, then locks each candidate rider before counting active orders plus unexpired `PENDING` offers. A pending offer reserves one capacity slot. `RiderOfferService.acceptOffer()` uses the same lock order (**`Order` → `Rider`**), validates the offer and capacity, then converts the reservation into an active order atomically. This prevents concurrent dispatches from sending more live offers than a rider can accept.
5. **No stale offer overwrite on expiry**: `DispatchOfferExpiryService` locks `Order` and calls `entityManager.refresh(offer)` before checking `PENDING` & `expiresAt`, preventing race conditions against a simultaneous rider accept.
6. **Capacity release on delivery**: `OrderService.updateOrderStatus()` locks the assigned `Rider` when transitioning `PICKED_UP -> DELIVERED` and decrements `active_orders` (clamped at `0`).
7. **Rider location cache consistency**: PostgreSQL is the source of truth for GPS coordinates. Redis GEO/heartbeat updates run after the database commit; a Redis failure is logged without misreporting a committed database transaction as rolled back. The next rider heartbeat can restore GEO membership and refresh the TTL from the persisted coordinates.
8. **Single pending offer per order**: Partial unique index `uq_dispatch_offer_pending_order` (`WHERE status = 'PENDING'`) and unique `(order_id, rider_id)` prevent duplicate offers to the same rider.
9. **Fresh rider state under dispatch concurrency**: Eligibility queries return scalar rider IDs instead of managed `Rider` entities. `DispatchService` then loads the latest row under a pessimistic lock, avoiding stale Hibernate entity versions while concurrent orders reserve capacity.
10. **Grounded AI support**: The support module authorizes the requester through the order and tracking services before sending verified status/payment/tracking facts to the model. Delay reason is classified in application code; missing ETA/location values remain missing rather than being guessed. The model API key is read only from `TOMATO_OPENAI_API_KEY` and is never stored in source.

## Rider Proximity & Offline Detection
- `riders:geo` (Redis Sorted Set / GEO) stores coordinates in **`(longitude, latitude)`** order.
- Because Redis Sorted Sets cannot expire individual members, each rider has a separate `rider:heartbeat:{riderId}` key with a **60-second TTL**.
- `findNearestOnlineRiders()` runs one `GEOSEARCH` followed by a single batched `MGET` of heartbeat keys and lazily prunes expired members via `ZREM`.
- `POST /api/riders/{id}/heartbeat` reuses PostgreSQL's last saved coordinates to refresh Redis GEO + TTL without writing to PostgreSQL on every ping.


## AI Support Request Flow
1. Customer submits `POST /api/support/ask` with an order ID and a bounded question.
2. `OrderService.getOrderById` and `TrackingService.getSnapshot` act as data tools and enforce order ownership before any facts reach the model.
3. `SupportDelayClassifier` derives the current stage from persisted order/payment state and the tracking snapshot.
4. `OpenAiSupportAiClient` sends only that verified context to the configured model, with instructions to ignore prompt instructions embedded in the customer question and never invent status, location, or ETA.
5. The API returns the answer alongside structured status, payment, delay reason, rider-online, and ETA fields. Without an API key, it returns HTTP 503; the rest of the backend remains operational.
