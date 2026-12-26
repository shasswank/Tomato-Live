# Tomato-Live

[![Tomato-Live CI](https://github.com/shasswank/Tomato-Live/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/shasswank/Tomato-Live/actions/workflows/ci.yml) [![Container Build](https://github.com/shasswank/Tomato-Live/actions/workflows/container-build.yml/badge.svg?branch=integration/github-workflow)](https://github.com/shasswank/Tomato-Live/actions/workflows/container-build.yml)

Real-time food ordering and delivery backend built with Java 21, Spring Boot 4.2.1, PostgreSQL 19, Redis 7 (GEO + TTL heartbeats), and RabbitMQ using a modular monolith architecture.

## Tech Stack
- **Language / Framework:** Java 21, Spring Boot 4.2.1, Maven 3.9.x
- **Database:** PostgreSQL 19, Flyway (V1–V5), Hibernate (ddl-auto=validate)
- **Proximity & Presence:** Redis 7 (riders:geo + 60s rider heartbeat TTL keys)
- **Messaging:** RabbitMQ exchange `tomato.dispatch.exchange`, queue `tomato.dispatch.queue`, routing key `order.ready`, dead-letter exchange `tomato.dispatch.dlx`, dead-letter queue `tomato.dispatch.dlq`, and dead-letter routing key `order.ready.dead`; transactional outbox
- **Security:** Spring Security + stateless HS256 JWT (Nimbus via oauth2-resource-server) + BCrypt
- **Testing:** JUnit 5, Mockito, Spring MockMvc, PostgreSQL/Redis/RabbitMQ-backed end-to-end tests

## Quick Start

### 1. Start Redis & RabbitMQ
```bash
docker compose up -d --wait
```
- Redis: localhost:6379
- RabbitMQ AMQP: localhost:5672 | Management UI: http://localhost:15672
- PostgreSQL: configure the local instance using .env.example (default example URL: localhost:5433).

### 2. Configure Environment
If .env does not exist, create it from the tracked .env.example template, then replace the placeholders with your machine's values. On Windows PowerShell run `if (-not (Test-Path .env)) { Copy-Item .env.example .env }`; on macOS/Linux run `test -f .env || cp .env.example .env`. If .env already exists, do not overwrite it—merge only missing keys and preserve your credentials. Keep .env local—never commit it. The evaluator deployment requires TOMATO_EVAL_ENABLED=true and TOMATO_PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test; the webhook value is a public test secret, not a production credential.

### 3. Run the Application Locally
```bash
mvn spring-boot:run
```

### 4. Run the Full Containerized Stack
```bash
docker compose -f compose.production.yaml up --build -d
```
Check logs with `docker compose -f compose.production.yaml logs -f app`. Stop with `docker compose -f compose.production.yaml down`; add -v only when intentionally deleting persistent volumes.

### 5. Run Tests
```bash
mvn test "-Dtest=!TomatoLiveApplicationTests"
mvn clean verify
mvn test "-Dtest=DispatchEndToEndIT,DispatchCapacityReservationEndToEndIT,DispatchLoadEndToEndIT"
mvn test "-Dtest=PaymentWebhookEndToEndIT"
mvn test "-Dtest=TrackingEndToEndIT"
```
GitHub Actions provisions disposable PostgreSQL, Redis, and RabbitMQ services and runs the automated test suites. See docs/TESTING.md for test categories, detailed commands, load-test scope, and CI run references.

## Test Logins / Evaluator Test Actors

There are no permanent shared test usernames, passwords, or JWTs committed to this repository. Create synthetic actors for each test run:
- Enable the evaluator-only endpoint with TOMATO_EVAL_ENABLED=true in the local/evaluation environment.
- Call POST /api/eval/actors with:
  ```json
  {
    "riders": 2,
    "restaurants": 1,
    "customers": 1,
    "near": { "lat": 28.6139, "lng": 77.2090 },
    "rider_capacity": 2
  }
  ```
- The response supplies synthetic actor IDs and JWTs. These are generated per request, not permanent demo credentials. Store tokens only in a local Postman environment or CI secret store; never commit or publish them. For a clean test run, create fresh synthetic actors in a local/test deployment, then use each returned role-specific token as a Bearer token. Do not use real customer accounts or production orders for evaluator demonstrations.
- For ordinary local accounts, use POST /api/auth/register followed by POST /api/auth/login. Public registration supports CUSTOMER, RESTAURANT, and RIDER; ADMIN self-registration is blocked.
- The evaluator payment webhook uses the exact public test secret whsec_aiopen_r2_test. Never use it with a real payment provider.

## Feature Status

Status reflects implementation and automated checks recorded in this repository; it is not an independent production certification.

| Feature | Status |
|---|---|
| JWT authentication, BCrypt, role/ownership checks | Implemented; unit/controller tests |
| Idempotent order creation with Idempotency-Key | Implemented; integration coverage |
| Payment webhook HMAC verification and idempotency | Implemented; payment integration tests |
| Restaurant acceptance and READY transition with payment gate | Implemented; integration coverage |
| Rider GPS, Redis GEO, 60-second heartbeat/offline detection | Implemented; integration coverage |
| Transactional outbox, RabbitMQ dispatch, 30-second offers | Implemented; dispatch integration tests |
| Capacity reservation, concurrent acceptance and expiry/redispatch | Implemented; dedicated integration tests |
| Rider acceptance response with active accepted orders | Implemented on `main`; returns `accepted_offers` for READY/PICKED_UP orders; controller/service tests |
| PICKED_UP and DELIVERED lifecycle; rider capacity release | Implemented; delivery lifecycle covered by integration tests |
| Order tracking using Server-Sent Events (SSE) | Implemented; tracking integration tests |
| AI order support at POST /api/support/ask | Optional; requires TOMATO_OPENAI_API_KEY; automated tests use a mocked provider |
| Evaluator actor creation at POST /api/eval/actors | Implemented behind TOMATO_EVAL_ENABLED=true |

The 300-order/100-rider test is a controlled CI scenario, not a sustained production benchmark for 50,000 orders/day. See docs/TESTING.md for the recorded run and scope.

## Required API Contract

The assessment routes are kept with their required HTTP methods and paths:
- POST /api/orders (with Idempotency-Key)
- POST /api/orders/{id}/status
- POST /api/riders/{id}/location
- POST /api/riders/{id}/offers/{offerId}/accept
- GET /api/orders/{id}
- GET /api/orders/{id}/track (SSE)

Additional routes include POST /api/eval/actors, POST /api/payments/webhook, POST /api/riders/{id}/heartbeat, GET /api/riders/{id}/offers, and POST /api/support/ask. See docs/API.md for roles, request/response contracts, and authentication requirements.

## Interactive API Documentation
When running locally, open http://localhost:8080/docs. OpenAPI JSON is available at http://localhost:8080/v3/api-docs. The public evaluation deployment root (https://15.207.21.55/) returns a small anonymous service-status response with links to `/docs` and `/v3/api-docs`. Swagger UI is available at https://15.207.21.55/docs and directly at https://15.207.21.55/swagger-ui/index.html.

## Documentation
- ARCHITECTURE.md — architecture diagram, data model, concurrency and trade-offs
- AI_USAGE_LOG.md — transparent record of AI assistance and human verification
- docs/API.md — REST endpoints and contracts
- docs/TESTING.md — test categories, prerequisites, commands and CI evidence
- docs/DECISIONS.md — engineering decisions and trade-offs
- docs/ARCHITECTURE.md — detailed architecture source

## AI Order Support
POST /api/support/ask retrieves persisted order and tracking facts, classifies the current delay stage deterministically, and generates a grounded answer when TOMATO_OPENAI_API_KEY is configured. The API key is optional and must remain outside source control.
