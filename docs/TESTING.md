# Testing Guide

## Test Categories

### 1. Unit & Controller Tests

These tests cover authentication/JWT, order state transitions, idempotency, payment signatures, rider GEO/heartbeat/eligibility, dispatch reservations, outbox retry handling, tracking/ETA, API validation, and grounded AI support.

Run the fast unit/controller suite (excluding the application-context test):

```bash
mvn test "-Dtest=!TomatoLiveApplicationTests"
```

### 2. Full Build & Verification

```bash
mvn clean verify
```

The latest GitHub run passed **156 standard tests**, with zero failures, errors, or skips.

### 3. Dispatch End-to-End Tests

Requires PostgreSQL, Redis, RabbitMQ, and local environment values from `.env`.

```bash
mvn test "-Dtest=DispatchEndToEndIT,DispatchCapacityReservationEndToEndIT,DispatchLoadEndToEndIT"
```

Coverage:
- `DispatchEndToEndIT`: GPS/heartbeat, payment-gated READY transition, transactional outbox, RabbitMQ dispatch, rider acceptance, capacity release, offer expiry/redispatch, and out-of-radius rejection.
- `DispatchCapacityReservationEndToEndIT`: verifies that pending offers reserve rider capacity and prevent a rider from receiving more live offers than its capacity.
- `DispatchLoadEndToEndIT`: creates 300 READY orders with 100 online riders (capacity 2), accepts offers concurrently, waits for the RabbitMQ queue to drain, and asserts zero duplicate accepted assignments and zero capacity violations.

**Latest load result:** 300 orders processed in **5.190 seconds**; 200 assigned (the maximum possible with 100 riders × capacity 2); 57.80 orders/second. The test asserts all 300 reach READY, all 200 available capacity slots are assigned, and no rider exceeds capacity.

### 8. Isolated Multi-Actor Local Simulation

This is the reusable, Docker-isolated scenario for exercising the API with multiple synthetic customers, restaurants, and riders. It uses a separate Compose project name, separate PostgreSQL/Redis/RabbitMQ volumes, and host port **18080**. It does not reuse or delete the data volumes of the normal `tomato-live-fullstack` stack.

Prerequisites: Docker Desktop, Bash (Git Bash or WSL on Windows), `curl`, `jq`, and Python 3. The normal local `.env` must already contain the required Compose credentials. **Do not overwrite or share your `.env`.** The test override enables evaluator actor creation only inside this isolated app.

Start the isolated stack from the repository root:

```bash
docker compose -p tomato-live-test -f compose.production.yaml -f compose.test.yaml up --build -d --wait
```

Run the default scenario (4 riders, 3 restaurants, 8 customers, 12 orders; capacity 2 per rider):

```bash
BASE_URL=http://127.0.0.1:18080 bash .github/scripts/multi-actor-simulation.sh
```

Change the actor/order counts without editing the script:

```bash
SIM_RIDERS=6 SIM_RESTAURANTS=4 SIM_CUSTOMERS=12 SIM_ORDERS=24 SIM_RIDER_CAPACITY=2 BASE_URL=http://127.0.0.1:18080 bash .github/scripts/multi-actor-simulation.sh
```

The simulator creates synthetic accounts, marks riders online, creates and pays orders using signed test webhooks, advances restaurant states, waits for dispatch offers, accepts offers as riders, and verifies delivery as the owning customers. It prints each delivered order and retains synthetic records in the isolated test database for inspection. The production 30-second dispatch-offer TTL is not shortened or modified.

Open Swagger at [http://localhost:18080/docs](http://localhost:18080/docs). Inspect logs with:

```bash
docker compose -p tomato-live-test -f compose.production.yaml -f compose.test.yaml logs -f app
```

Stop only the isolated test containers (persistent test volumes are retained):

```bash
docker compose -p tomato-live-test -f compose.production.yaml -f compose.test.yaml down
```

Only use `down -v` if you intentionally want to delete the isolated synthetic test database, Redis, and RabbitMQ volumes. Never run cleanup commands against the normal project to clear test data.

GitHub's full-stack container workflow also runs this simulation with 4 riders, 3 restaurants, 8 customers, and 12 complete orders before the live Groq support smoke test.

### 4. Rider Offline Expiry End-to-End Test

```bash
mvn test "-Dtest=RiderOfflineExpiryEndToEndIT"
```

Verifies the production heartbeat TTL is configured at 60 seconds, then shortens the test key TTL to one second. It confirms the expired rider is excluded from online proximity search and pruned from the Redis GEO index without making CI wait a full minute.

### 5. Payment Webhook End-to-End Test

```bash
mvn test "-Dtest=PaymentWebhookEndToEndIT"
```

Covers concurrent duplicate webhook delivery, cancelled-order payment protection, invalid signatures, and amount precision validation against PostgreSQL.

### 6. Tracking End-to-End Test

```bash
mvn test "-Dtest=TrackingEndToEndIT"
```

Covers authenticated HTTP/SSE tracking, JSON contracts, rider location updates, ETA behavior, ownership rejection, and terminal stream closure for delivered/cancelled orders.

### 7. AI Support Tests

The standard suite includes tests for:
- Retrieving the persisted order and tracking snapshot before constructing the model prompt.
- Rejecting unauthorized order access before invoking tracking or AI.
- Deterministic delay-stage classification.
- OpenAI request construction, verified context inclusion, and response parsing using a mocked HTTP server.
- Returning a clear provider-unavailable result when `TOMATO_OPENAI_API_KEY` is not configured.

These tests do not call the live OpenAI API. A live provider smoke test still requires an authorized API key.

## GitHub Actions CI

Workflow: [Tomato-Live CI](../.github/workflows/ci.yml)

On pull requests targeting `main`, GitHub Actions:
1. Starts disposable PostgreSQL 19, Redis 7, and RabbitMQ services.
2. Installs Java 21 and restores Maven dependencies.
3. Runs `mvn clean verify` (156 standard tests).
4. Runs the infrastructure-backed integration suite explicitly (15 tests): dispatch, payment, tracking, rider offline expiry, capacity reservation, and 300-order load.

**Latest verified GitHub CI run:** [View CI run](https://github.com/shasswank/Tomato-Live/actions/runs/51665975181) — 156 standard tests and 15 integration tests passed; zero failures, errors, or skips.

CI uses disposable service containers and synthetic credentials; it does not use the developer's local `.env` file or local database.

A separate [Tomato-Live Container Build workflow](../.github/workflows/container-build.yml) passed on the same commit. It validates `compose.production.yaml`, builds and starts the full application + PostgreSQL + Redis + RabbitMQ stack, verifies registration/login/JWT, OpenAPI `/docs`, evaluator actor creation, rider APIs, order idempotency, signed and duplicate payment webhooks, order lifecycle, and the authenticated support endpoint's expected HTTP 503 when no AI key is configured. [View full-stack runtime run](https://github.com/shasswank/Tomato-Live/actions/runs/51665975190).

## Local Infrastructure Notes
- The checked-in `docker-compose.yml` starts Redis and RabbitMQ. PostgreSQL is expected to be available separately; the example local URL uses port `5433`.
- If `mvn spring-boot:run` is running during dispatch E2E testing, it may also consume from `tomato.dispatch.queue`. Stop the local application when you want all consumer activity isolated to the test process.
- For generated AI support answers, set `TOMATO_OPENAI_API_KEY` in the local `.env`. The API key is optional for application startup but required for `POST /api/support/ask`.
- Never run destructive database cleanup against a non-test database. E2E cleanup must remain scoped to the unique synthetic records created by each test.
