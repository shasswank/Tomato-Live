# Tomato-Live Architecture

This is the submission-facing architecture overview. Detailed implementation notes remain in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md); engineering decisions are listed in [docs/DECISIONS.md](docs/DECISIONS.md).

## System Overview

Tomato-Live is a Java 21 / Spring Boot modular monolith. PostgreSQL is the source of truth for orders, users, payments, rider and restaurant records, and dispatch offers. Redis supports rider proximity and online-presence lookups. RabbitMQ carries asynchronous order-ready dispatch events using the exact exchange `tomato.dispatch.exchange`, queue `tomato.dispatch.queue`, and routing key `order.ready`; dead letters use `tomato.dispatch.dlx`, `tomato.dispatch.dlq`, and `order.ready.dead`. A transactional outbox bridges PostgreSQL transactions and message publication.

```mermaid
flowchart LR
    C[Customer] -->|POST /api/orders| API[Spring Boot API]
    R[Restaurant] -->|Accept / Ready| API
    API --> DB[(PostgreSQL)]
    PAY[Payment Provider] -->|HMAC webhook| API
    API -->|same transaction| OUT[(outbox_events)]
    PUB[OutboxPublisherService] --> MQ[RabbitMQ]
    MQ --> CON[OrderReadyConsumer]
    CON --> DS[DispatchService]
    DS -->|nearby + online riders| REDIS[(Redis GEO + heartbeat TTL)]
    DS -->|create expiring offer| DB
    RIDER[Rider Client] -->|GPS + heartbeat| API
    RIDER -->|get / accept offer| API
    API -->|SSE tracking| C
    API -->|optional grounded question| AI[AI Support Provider]
```

## Main Components
- **auth / user** — stateless HS256 JWT authentication, BCrypt password hashing, role-based authorization and ownership checks.
- **order** — idempotent order creation and lifecycle state machine: PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED; CANCELLED is terminal.
- **payment** — raw-body HMAC-SHA256 webhook verification, timestamp tolerance and idempotent event processing.
- **restaurant** — pickup-location persistence and owner/admin location APIs.
- **rider** — GPS persistence, heartbeat refresh, active-offer retrieval and offer acceptance.
- **dispatch** — transactional outbox publisher, RabbitMQ consumer, nearest eligible rider selection, offer expiry and redispatch.
- **tracking** — authenticated Server-Sent Events (SSE) stream with status/location/ETA snapshots.
- **support** — optional AI-backed order support grounded in persisted order and tracking facts.
- **eval** — synthetic test-actor creation, disabled unless TOMATO_EVAL_ENABLED=true.
- **common** — shared error handling, validation and application-wide exceptions.

## Data Model

The following is a logical domain view of the main persisted records and relationships. Exact column definitions and constraints are maintained in Flyway migrations and JPA entities.

```mermaid
erDiagram
    APP_USER ||--o{ ORDER : places_or_owns
    APP_USER ||--o| RIDER : rider_profile
    APP_USER ||--o| RESTAURANT_LOCATION : restaurant_profile
    ORDER ||--o{ PAYMENT_EVENT : payment_events
    ORDER ||--o{ DISPATCH_OFFER : offers
    APP_USER ||--o{ DISPATCH_OFFER : receives
    ORDER ||--o{ TRACKING_EVENT : emits
    ORDER ||--o{ OUTBOX_EVENT : publishes
```

Core concepts:
- **User / role**: authenticated customer, restaurant, rider or admin identity.
- **Order**: customer-owned order, restaurant association, total, payment state, lifecycle status and optional assigned rider.
- **Restaurant location**: pickup coordinates used for dispatch distance calculations.
- **Rider state**: capacity, active-order count and persisted latest coordinates; Redis maintains the fast online/proximity index.
- **Payment event**: provider event ID and processing outcome, with uniqueness used to make webhook delivery idempotent.
- **Dispatch offer**: order/rider pair, status and expiry timestamp; database constraints prevent multiple pending offers for one order and duplicate offers to the same rider.
- **Outbox event**: durable event written in the same transaction as the order-ready state change and later published to RabbitMQ.
- **Tracking event**: order lifecycle and rider-location updates used to notify the SSE stream.

The ER diagram is a logical domain view, not a literal one-to-one rendering of every physical column or foreign-key name.

## Messaging Contract

| Purpose | Exact RabbitMQ name |
|---|---|
| Dispatch exchange | `tomato.dispatch.exchange` |
| Dispatch queue | `tomato.dispatch.queue` |
| Dispatch routing key | `order.ready` |
| Dead-letter exchange | `tomato.dispatch.dlx` |
| Dead-letter queue | `tomato.dispatch.dlq` |
| Dead-letter routing key | `order.ready.dead` |

These names match `RabbitMQConfig` and are kept unchanged.

## Key Flows

### Order and payment
1. Customer creates an order with POST /api/orders and an Idempotency-Key.
2. Payment provider calls POST /api/payments/webhook; the service validates the HMAC signature and processes each event ID once.
3. Restaurant transitions the paid order through ACCEPTED to READY.
4. The READY state and an ORDER_READY outbox record commit atomically.

### Asynchronous rider dispatch
1. OutboxPublisherService publishes committed events to RabbitMQ.
2. OrderReadyConsumer invokes DispatchService.
3. Dispatch searches nearby riders in Redis GEO, checks heartbeat TTLs, capacity and pending reservations, then creates a time-limited offer.
4. RiderOfferService validates the offer and locks the order and rider before assignment, preventing double assignment and capacity races.
5. Expired offers are marked expired and dispatch can continue to the next eligible rider.

### Delivery and live tracking
1. The assigned rider transitions the order from READY to PICKED_UP, then PICKED_UP to DELIVERED.
2. Delivery releases one unit of the rider's active-order capacity.
3. GET /api/orders/{id}/track streams tracking events over SSE to an authorized customer/admin.

## Engineering Trade-offs

| Decision | Benefit | Cost / limitation |
|---|---|---|
| Modular monolith instead of microservices | Simple deployment and local development; database transactions stay local | Modules scale together; boundaries are enforced by package design rather than network isolation |
| PostgreSQL as source of truth | Strong transactions, constraints and row-level locking for order/assignment invariants | Hot rows and database contention can limit throughput under extreme concurrency |
| Transactional outbox + RabbitMQ | Prevents losing the READY event between DB commit and broker publish | Requires polling, retry handling, idempotent consumers and broker monitoring |
| Redis GEO + separate heartbeat TTL keys | Fast proximity search and automatic online expiry | Redis is a derived cache; after-commit updates can fail and need heartbeat-based repair |
| Pessimistic order-then-rider locking | Makes assignment and capacity reservation decisions atomic | Lock contention can reduce throughput; every code path must preserve lock order |
| 30-second offer expiry | Quickly redispatches when a rider does not respond | Short windows can be inconvenient on slow networks; timeout policy may need tuning |
| SSE for tracking | Simple server-to-client streaming over HTTP | One long-lived connection per tracking client; reconnect and proxy timeout behavior need configuration |
| Optional external AI support | Natural-language explanations grounded in application facts | Depends on provider availability, latency and API cost; core ordering must work without it |

## Required API Contract
The assessment routes are documented with their exact methods and paths in [docs/API.md](docs/API.md):
- POST /api/orders
- POST /api/orders/{id}/status
- POST /api/riders/{id}/location
- POST /api/riders/{id}/offers/{offerId}/accept
- GET /api/orders/{id}
- GET /api/orders/{id}/track (SSE)

Additional endpoints include POST /api/eval/actors, POST /api/payments/webhook, POST /api/riders/{id}/heartbeat, GET /api/riders/{id}/offers, and POST /api/support/ask.

## Further Reading
- [Detailed architecture](docs/ARCHITECTURE.md)
- [API reference](docs/API.md)
- [Testing and CI evidence](docs/TESTING.md)
- [Engineering decisions](docs/DECISIONS.md)
