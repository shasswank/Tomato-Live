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
- **`dispatch`**: Transactional outbox (`outbox_events`), RabbitMQ publisher & consumer, nearest-rider offer creation (`30s` expiry), scheduled expiry & re-dispatch.
- **`eval`**: Env-flagged `POST /api/eval/actors` (`app.eval.enabled=true`) for seeding test actors.
- **`common`**: `ErrorResponse`, `GlobalExceptionHandler`, shared exceptions.

## Concurrency & Reliability Guarantees
1. **Idempotent order creation**: `UNIQUE(idempotency_key)` + insert outside outer `@Transactional` so losing concurrent writers catch `DataIntegrityViolationException` and fetch the winner in a fresh transaction.
2. **Idempotent payment webhooks**: `payment_events` unique `event_id` inserted first inside `TransactionTemplate`; unrelated DB errors are rethrown.
3. **No lost `ORDER_READY` events**: Order status update to `READY` and `outbox_events` insert happen in the same PostgreSQL transaction. `OutboxPublisherService` caps failures at `5` retries (`status = 'FAILED'`).
4. **No double rider assignment or capacity overrun**: `RiderOfferService.acceptOffer()` acquires pessimistic locks in strict order (**`Order` → `Rider`**), checks `PENDING`, expiry, `READY`, unassigned, `available`, and `active_orders < capacity`, then updates all three records atomically.
5. **No stale offer overwrite on expiry**: `DispatchOfferExpiryService` locks `Order` and calls `entityManager.refresh(offer)` before checking `PENDING` & `expiresAt`, preventing race conditions against a simultaneous rider accept.
6. **Capacity release on delivery**: `OrderService.updateOrderStatus()` locks the assigned `Rider` when transitioning `PICKED_UP -> DELIVERED` and decrements `active_orders` (clamped at `0`).
7. **Rider location cache consistency**: PostgreSQL is the source of truth for GPS coordinates. Redis GEO/heartbeat updates run after the database commit; a Redis failure is logged without misreporting a committed database transaction as rolled back. The next rider heartbeat can restore GEO membership and refresh the TTL from the persisted coordinates.\n8. **Single pending offer per order**: Partial unique index `uq_dispatch_offer_pending_order` (`WHERE status = 'PENDING'`) and unique `(order_id, rider_id)` prevent duplicate offers to the same rider.

## Rider Proximity & Offline Detection
- `riders:geo` (Redis Sorted Set / GEO) stores coordinates in **`(longitude, latitude)`** order.
- Because Redis Sorted Sets cannot expire individual members, each rider has a separate `rider:heartbeat:{riderId}` key with a **60-second TTL**.
- `findNearestOnlineRiders()` runs one `GEOSEARCH` followed by a single batched `MGET` of heartbeat keys and lazily prunes expired members via `ZREM`.
- `POST /api/riders/{id}/heartbeat` reuses PostgreSQL's last saved coordinates to refresh Redis GEO + TTL without writing to PostgreSQL on every ping.
