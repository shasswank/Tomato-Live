# Tomato-Live Agent Instructions

## Stack & Layout
- Java 21, Spring Boot 4.2.1, Maven 3.9.x, PostgreSQL 19 (`5433/tomato_live`), Redis 7 (`6379`), RabbitMQ (`5672`).
- Modular monolith under `src/main/java/com/tomatolive`: `auth`, `user`, `customer`, `restaurant`, `rider`, `order`, `payment`, `dispatch`, `eval`, `common`, `config`.
- Flyway migrations (`V1`–`V5`) under `src/main/resources/db/migration`; Hibernate uses `ddl-auto=validate`.
- Local env loaded from gitignored `.env` via `spring.config.import=optional:file:.env[.properties]`. Never read, print, or commit secret values.

## Non-Negotiable Rules
- Preserve local **30-second** dispatch offer expiry (`DispatchService.OFFER_TIMEOUT_SECONDS = 30`) and `DispatchOfferExpiryService` + its test.
- Never run `git reset --hard`, `git clean -fd`, force-push, destructive DB resets, or delete existing data without explicit approval.
- Never commit or push without explicit user approval.
- Never claim tests passed unless actually executed; report exact counts and failures.
- Keep unit tests fast (no infra required) and isolate E2E tests (`*IT.java`) with unique synthetic data and safe cleanup.
- Before starting a task, read `docs/PROJECT_STATUS.md` and only the relevant source files.

## Key Commands
- Unit & controller tests: `mvn test "-Dtest=!TomatoLiveApplicationTests"`
- E2E dispatch test (requires PostgreSQL + Redis + RabbitMQ + `.env`): `mvn test "-Dtest=DispatchEndToEndIT"`
- Local Redis & RabbitMQ: `docker compose up -d --wait`
