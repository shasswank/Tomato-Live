# Tomato-Live

Real-time food ordering and delivery backend built with Java 21, Spring Boot 4.2.1, PostgreSQL 19, Redis 7 (GEO + TTL heartbeats), and RabbitMQ using a modular monolith architecture.

## Tech Stack
- **Language / Framework:** Java 21, Spring Boot 4.2.1, Maven 3.9.16
- **Database:** PostgreSQL 19 (`localhost:5433/tomato_live`), Flyway (`V1`–`V5`), Hibernate (`ddl-auto=validate`)
- **Proximity & Presence:** Redis 7 (`riders:geo` + 60s `rider:heartbeat:{id}` TTL keys)
- **Messaging:** RabbitMQ (`tomato.dispatch.exchange` / `tomato.dispatch.queue`) + transactional outbox
- **Security:** Spring Security + stateless HS256 JWT (Nimbus via `oauth2-resource-server`) + BCrypt
- **Testing:** JUnit 5, Mockito, Spring MockMvc, Spring Boot E2E (`DispatchEndToEndIT`)

## Quick Start

### 1. Start Redis & RabbitMQ
```bash
docker compose up -d --wait
```
- Redis: `localhost:6379`
- RabbitMQ AMQP: `localhost:5672` | Management UI: `http://localhost:15672`

### 2. Configure Environment
Copy `.env.example` to `.env` (never commit `.env`) and fill in local values for PostgreSQL, JWT (`32+` bytes), payment webhook secret, Redis, RabbitMQ, and `TOMATO_EVAL_ENABLED`.

### 3. Run the Application
```bash
mvn spring-boot:run
```

### 4. Run Tests
```bash
# Fast unit & controller tests (no infra required)
mvn test "-Dtest=!TomatoLiveApplicationTests"

# Full build & verification (requires PostgreSQL + Redis + RabbitMQ + .env)
mvn clean verify

# Isolated dispatch end-to-end test (creates & cleans up synthetic Bengaluru data)
mvn test "-Dtest=DispatchEndToEndIT"
```

## Documentation
- [AGENTS.md](AGENTS.md) — project rules & quick commands
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — module flow, concurrency & Redis GEO design
- [docs/API.md](docs/API.md) — REST endpoints and contracts
- [docs/TESTING.md](docs/TESTING.md) — test categories, prerequisites, and commands
- [docs/DECISIONS.md](docs/DECISIONS.md) — key engineering decisions and trade-offs
- [docs/PROJECT_STATUS.md](docs/PROJECT_STATUS.md) — completed, verified, and pending work
