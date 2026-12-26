# AI Usage Log

This log records AI assistance used during Tomato-Live development. AI tools served as development aids; suggestions were reviewed, adapted and tested under the project owner's direction. This is not a claim that AI independently designed, implemented or verified the complete project.

## Tools and purposes
- **ChatGPT** — used for architecture discussions, debugging hypotheses, API-contract review, explanations of Spring Boot / PostgreSQL / Redis / RabbitMQ behavior, test-scenario design, CI-result interpretation and documentation drafting.
- **Antigravity / coding-agent workflow** — used to assist with repository inspection, targeted code changes, test updates and implementation review under developer direction.

## Areas where AI assistance was used
1. **Architecture and design:** discussed modular-monolith boundaries, transactional outbox, asynchronous RabbitMQ dispatch, Redis GEO plus heartbeat TTLs, idempotency, locking order and SSE tracking.
2. **Implementation support:** assisted with code exploration and targeted changes around dispatch, rider offers, location-cache behavior, webhook handling, tracking and optional AI order support.
3. **Testing and debugging:** helped formulate unit, controller, integration and adversarial test cases; interpret test failures and runtime responses; and investigate race conditions, payment signature validation, offer expiry and rider capacity.
4. **Documentation:** assisted in drafting and organizing README, API, architecture, testing and engineering-decision documentation.

## Human review and verification
- The project owner directed requirements, reviewed changes and used local/API/CI results to assess changes.
- Automated tests and GitHub Actions provide the verification evidence linked from docs/TESTING.md.
- AI-generated explanations or code are not treated as proof of correctness; behavior is checked through code review, tests and runtime validation.
- Production credentials, JWTs, personal access tokens and private environment-file values are not intentionally included in this log.

## Known limitations
- AI assistance does not replace independent security review, production load testing, observability or operational-readiness checks.
- The recorded 300-order/100-rider scenario is a controlled CI test, not proof of sustained production capacity at 50,000 orders per day.
- Optional AI order support requires a separately configured provider API key and is not required for the core ordering/dispatch flow.
