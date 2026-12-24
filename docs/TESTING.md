# Testing Guide

## Test Categories

### 1. Unit & Controller Tests
These tests cover services, state machines, JWT signing, webhook HMAC verification, dispatch diagnostics, rider GEO/heartbeat/eligibility behavior, outbox retry handling, consumer parsing, and MockMvc security/validation contracts.

Run the fast unit/controller suite (excluding the application-context test):

```bash
mvn test "-Dtest=!TomatoLiveApplicationTests"
```

### 2. Full Build & Verification
The full verification command compiles the application, runs the standard Maven test lifecycle, validates the application context, and packages the application.

```bash
mvn clean verify
```

**Latest local result reported by the project owner (2026-12-25):** `BUILD SUCCESS` — **148/148 tests passed**, with 0 failures, 0 errors, and 0 skipped (this local run preceded the three additional rider-location cache listener tests).

### 3. Dispatch End-to-End Test
Requires PostgreSQL, Redis, RabbitMQ, and local environment values from `.env`.

```bash
mvn test "-Dtest=DispatchEndToEndIT"
```

The test covers:
1. GPS + heartbeat and GEO/TTL verification.
2. Order placement and signed payment webhook.
3. `ACCEPTED` → `READY`, transactional outbox publication, RabbitMQ consumption, and rider offer creation.
4. Rider acceptance, `PICKED_UP` → `DELIVERED`, and rider capacity release.
5. Deterministic offer expiry and redispatch.
6. Out-of-radius dispatch rejection.

The test uses unique synthetic accounts and coordinates and cleans up only its own test data.

### 4. Payment Webhook End-to-End Test

```bash
mvn test "-Dtest=PaymentWebhookEndToEndIT"
```

Covers concurrent duplicate webhook delivery, cancelled-order payment protection, invalid signatures, and amount precision validation against PostgreSQL.

### 5. Tracking End-to-End Test

```bash
mvn test "-Dtest=TrackingEndToEndIT"
```

Covers authenticated HTTP/SSE tracking, JSON contracts, rider location updates, ETA behavior, ownership rejection, and terminal stream closure for delivered/cancelled orders.

## GitHub Actions CI

Workflow: [Tomato-Live CI](../.github/workflows/ci.yml)

On pushes to `integration/github-workflow` and pull requests targeting `main`, GitHub Actions:
1. Starts disposable PostgreSQL 19, Redis 7, and RabbitMQ services.
2. Installs Java 21 and restores Maven dependencies.
3. Runs `mvn clean verify`.
4. Runs `DispatchEndToEndIT`, `PaymentWebhookEndToEndIT`, and `TrackingEndToEndIT` explicitly.

**Latest verified GitHub CI run:** commit `307c57dcb5808858baf74c9994acf0bf7f89b6b4` passed the standard suite (**151 tests, 0 failures/errors/skips**) and all three infrastructure-backed end-to-end suites (**12 tests, 0 failures/errors/skips**). [View CI run](https://github.com/shasswank/Tomato-Live/actions/runs/51658745048).

CI uses disposable service containers and synthetic credentials; it does not use the developer's local `.env` file or local database.

A separate [Tomato-Live Container Build workflow](../.github/workflows/container-build.yml) passed on the same commit. It uses synthetic environment values to validate `compose.production.yaml`, build and start the full application + PostgreSQL + Redis + RabbitMQ stack, poll `GET /api/auth/me` until it returns the expected unauthenticated `401`, register a synthetic customer, log in, call the protected endpoint with the issued JWT, and query PostgreSQL to confirm Flyway migration history exists. On failure it prints service logs, then stops the Compose stack without deleting volumes. [View full-stack runtime run](https://github.com/shasswank/Tomato-Live/actions/runs/51658745039). This is an ephemeral CI smoke test, not a deployment; it does not use the developer's `.env`.

## Local Infrastructure Notes
- The checked-in `docker-compose.yml` starts Redis and RabbitMQ. PostgreSQL is expected to be available separately; the example local URL uses port `5433`.
- If `mvn spring-boot:run` is running during dispatch E2E testing, it may also consume from `tomato.dispatch.queue`. Stop the local application when you want all consumer activity isolated to the test process.
- Never run destructive database cleanup against a non-test database. E2E cleanup must remain scoped to the unique synthetic records created by each test.
