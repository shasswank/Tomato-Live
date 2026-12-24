# Engineering Decisions

1. **Modular Monolith over Microservices**
   - Single Spring Boot deployment keeps transactions, debugging, and local development simple while preserving strict package boundaries for 50k orders/day scale.
2. **Nimbus HS256 JWT (`spring-boot-starter-security-oauth2-resource-server`)**
   - Avoids `jjwt-jackson` Jackson 2/3 compatibility friction on Spring Boot 4 and removes custom servlet filter boilerplate.
3. **Redis GEO + Separate 60s Heartbeat TTL Keys**
   - Redis Sorted Sets (`GEO`) do not support per-member TTLs. Storing `rider:heartbeat:{riderId}` with `EX 60` gives automatic offline detection while batched `MGET` avoids N+1 Redis round-trips.
4. **30-Second Offer Expiry (Local Policy)**
   - Rider heartbeat TTL (60s, "is the rider online?") and offer expiry (30s, "how long does a rider have to respond?") are separate concepts. The 30s expiry keeps dispatch responsive when a rider ignores an offer.
5. **Transactional Outbox + RabbitMQ**
   - Writing `ORDER_READY` into `outbox_events` inside the order status transaction guarantees atomicity between PostgreSQL and RabbitMQ without distributed 2PC transactions.
6. **Outbox Retry Cap (`MAX_RETRIES = 5`)**
   - Prevents poison messages or persistent broker failures from retrying infinitely in the background polling loop; events transition to `FAILED` with `last_error` recorded.
7. **Pessimistic Locking Order (`Order` → `Rider`)**
   - Consistent lock ordering across `RiderOfferService.acceptOffer()` and `DispatchOfferExpiryService` prevents deadlocks and guarantees single assignment and capacity safety.
8. **Adding `PUT/GET /api/restaurants/{userId}/location`**
   - Previously `restaurant_locations` could only be created via `POST /api/eval/actors`. Exposing owner/admin location endpoints makes testing and operating coordinate updates safe without manual SQL edits.
9. **Mixed Jackson 2/3 Status (Known Technical Debt)**
   - `PaymentWebhookService` and `SecurityConfig` use Spring Boot 4's Jackson 3 (`tools.jackson.*`), while `OrderReadyConsumer`, `OutboxPublisherService`, and `JacksonConfig` currently use Jackson 2 (`com.fasterxml.jackson.*`). Kept as-is during stabilization to avoid risky unrelated refactors; scheduled for unification later.
