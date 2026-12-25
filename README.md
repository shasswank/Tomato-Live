# Tomato-Live

[![Tomato-Live CI](https://github.com/shasswank/Tomato-Live/actions/workflows/ci.yml/badge.svg?branch=integration/github-workflow)](https://github.com/shasswank/Tomato-Live/actions/workflows/ci.yml) [![Container Build](https://github.com/shasswank/Tomato-Live/actions/workflows/container-build.yml/badge.svg?branch=integration/github-workflow)](https://github.com/shasswank/Tomato-Live/actions/workflows/container-build.yml)

Real-time food ordering and delivery backend built with Java 21, Spring Boot 4.2.1, PostgreSQL 19, Redis 7 (GEO + TTL heartbeats), and RabbitMQ using a modular monolith architecture.

## Tech Stack
- **Language / Framework:** Java 21, Spring Boot 4.2.1, Maven 3.9.x
- **Database:** PostgreSQL 19, Flyway (V1–V5), Hibernate (`ddl-auto=validate`)
- **Proximity & Presence:** Redis 7 (`riders:geo` + 60s `rider:heartbeat:{id}` TTL keys)
- **Messaging:** RabbitMQ (`tomato.dispatch.exchange` / `tomato.dispatch.queue`) + transactional outbox
- **Security:** Spring Security + stateless HS256 JWT (Nimbus via `oauth2-resource-server`) + BCrypt
- **Testing:** JUnit 5, Mockito, Spring MockMvc, PostgreSQL/Redis/RabbitMQ-backed end-to-end tests

## Quick Start

### 1. Start Redis & RabbitMQ
```bash
docker compose up -d --wait
```
- Redis: `localhost:6379`
- RabbitMQ AMQP: `localhost:5672` | Management UI: `http://localhost:15672`
- PostgreSQL: configure the local instance using `.env.example` (default example URL: `localhost:5433`).

### 2. Configure Environment
If `.env` does not exist, create it from the tracked `.env.example` template, then replace the placeholders with your machine's values. On Windows PowerShell run `if (-not (Test-Path .env)) { Copy-Item .env.example .env }`; on macOS/Linux run `test -f .env || cp .env.example .env`. If `.env` already exists, do not overwrite it—merge only missing keys from the example and preserve your real local credentials. The template lists the environment keys required by the application and Compose setup. For the evaluator deployment only, set `TOMATO_EVAL_ENABLED=true` and keep `TOMATO_PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test` exactly as specified in the brief. The webhook value is a public test secret, not a production credential. Keep `.env` local—never commit it. When a new environment variable is added to the application or Compose configuration, update `.env.example` with a safe placeholder (never a real credential).

### 3. Run the Application Locally
```bash
mvn spring-boot:run
```

### 4. Run the Full Containerized Stack
The production-oriented Compose file starts the application, PostgreSQL, Redis, and RabbitMQ on a private Compose network. It publishes only the application port.

```bash
docker compose -f compose.production.yaml up --build -d
```

Check application logs with `docker compose -f compose.production.yaml logs -f app`. Stop the stack with `docker compose -f compose.production.yaml down`; add `-v` only when you intentionally want to delete persistent database/broker/cache volumes.

### 5. Run Tests
```bash
# Fast unit & controller tests (no external infrastructure)
mvn test "-Dtest=!TomatoLiveApplicationTests"

# Full build and application-context verification
mvn clean verify

# Individual infrastructure-backed end-to-end suites
mvn test "-Dtest=DispatchEndToEndIT"
mvn test "-Dtest=PaymentWebhookEndToEndIT"
mvn test "-Dtest=TrackingEndToEndIT"
```

GitHub Actions runs two workflows on pushes to `integration/github-workflow` and pull requests targeting `main`: **Tomato-Live CI** provisions PostgreSQL, Redis, and RabbitMQ, then runs `mvn clean verify` and all three end-to-end suites; **Tomato-Live Container Build** validates the production Compose file, builds and starts the complete application stack, checks unauthenticated access, exercises registration/login/JWT-protected API access, and verifies that Flyway migrations were applied.

### Isolated Multi-Actor Test Environment

For a separate local stack with synthetic users and data, see [the multi-actor testing guide](docs/TESTING.md#8-isolated-multi-actor-local-simulation). It runs on port 18080 with separate Compose volumes and does not alter the normal local stack or your `.env`.

## Interactive API Documentation
When the application is running, open [Swagger UI](http://localhost:8080/docs) to explore and execute the API. The generated OpenAPI JSON is available at `http://localhost:8080/v3/api-docs`.

## Documentation
- [AGENTS.md](AGENTS.md) — project rules & quick commands
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — module flow, concurrency & Redis GEO design
- [docs/API.md](docs/API.md) — REST endpoints and contracts
- [docs/TESTING.md](docs/TESTING.md) — test categories, prerequisites, and commands
- [docs/DECISIONS.md](docs/DECISIONS.md) — key engineering decisions and trade-offs
- [docs/PROJECT_STATUS.md](docs/PROJECT_STATUS.md) — completed, verified, and pending work

## AI Order Support
- `POST /api/support/ask` retrieves persisted order and tracking facts, classifies the current delay stage, and generates a grounded answer when `TOMATO_OPENAI_API_KEY` is configured.
