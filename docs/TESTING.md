# Testing Guide

## Test Categories

### 1. Unit & Controller Tests (No Infrastructure Required)
Covers services, state machines, JWT signing, webhook HMAC verification, dispatch diagnostics, rider GEO/heartbeat/eligibility mocks, outbox retry capping, consumer parsing, and MockMvc security/validation contracts.

```bash
mvn test "-Dtest=!TomatoLiveApplicationTests"
```
**Latest executed result (2026-12-24):** `130/130` passed (part of `mvn clean verify` below).

### 2. Full Build & Verification (Requires PostgreSQL + Redis + RabbitMQ + `.env`)
Runs compilation, all unit/controller tests, `TomatoLiveApplicationTests`, and JAR repackaging.

```bash
mvn clean verify
```
**Latest executed result (2026-12-24):** `BUILD SUCCESS` — **143/143 passed** (`0` failures, `0` errors, `0` skipped) via `mvn -o verify`.

### 3. Isolated Dispatch End-to-End Test (Requires PostgreSQL + Redis + RabbitMQ + `.env`)
`DispatchEndToEndIT` (`src/test/java/com/tomatolive/dispatch/DispatchEndToEndIT.java`) tests the real workflow end-to-end using isolated Bengaluru coordinates (`12.9716, 77.5946`) and unique `@tomato-live.invalid` accounts, then cleans up only its own rows and Redis keys in `@AfterEach`:
1. Full lifecycle: GPS + heartbeat → GEO/TTL verification → order placement → HMAC-signed payment webhook → `ACCEPTED` → `READY` → outbox → RabbitMQ → `30s` offer creation → accept → `PICKED_UP` → `DELIVERED` → `active_orders` decremented to `0`.
2. Expiry fallback: forces `expires_at` into the past deterministically (no 30s sleep), runs `DispatchOfferExpiryService.processExpiredOffers()`, verifies offer #1 is `EXPIRED` and offer #2 (`PENDING`) targets rider #2.
3. Out-of-radius mismatch: restaurant at `(13.5, 78.5)` vs rider at `(12.9716, 77.5946)` verifies no offer is created and diagnostic logs explain why.

```bash
mvn test "-Dtest=DispatchEndToEndIT"
```
**Latest executed result (2026-12-24):** `BUILD SUCCESS` — **3/3 passed** (`0` failures, `0` errors, `0` skipped).

> **Note:** If a local `mvn spring-boot:run` app is running at the same time, both processes consume from `tomato.dispatch.queue`. That still passes cleanly because both share the same database and Redis, though stop the local app if you want all consumer logs inside the Maven test output.
