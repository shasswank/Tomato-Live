# Tomato-Live API Reference

## OpenAPI documentation
- Interactive Swagger UI: `GET /docs`
- OpenAPI JSON: `GET /v3/api-docs`
- OpenAPI YAML: `GET /v3/api-docs.yaml`

The specification is generated from the running Spring MVC controllers using Springdoc OpenAPI.

All protected endpoints expect `Authorization: Bearer <jwt>`. Errors follow:
```json
{
  "timestamp": "2026-12-24T08:30:00Z",
  "status": 400,
  "error": "Bad Request",
  "message": "Validation failed",
  "path": "/api/orders",
  "details": {}
}
```

## Authentication
| Method | Endpoint | Auth | Purpose |
|---|---|---|---|
| `POST` | `/api/auth/register` | Public | Register `CUSTOMER`, `RESTAURANT`, or `RIDER` (`ADMIN` self-register blocked) |
| `POST` | `/api/auth/login` | Public | Authenticate and receive Bearer JWT |
| `GET` | `/api/auth/me` | Authenticated | Return current user's `userId`, `email`, `role` |

## Orders
| Method | Endpoint | Role | Purpose |
|---|---|---|---|
| `POST` | `/api/orders` | `CUSTOMER` | Create order (supports optional `Idempotency-Key` header) |
| `GET` | `/api/orders/{id}` | Owner / Assigned Rider / `ADMIN` | Fetch order (`id`, `status`, `total`) |
| `POST` | `/api/orders/{id}/status` | Role & transition restricted | Transition `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED` or `CANCELLED` |
| `GET` | `/api/orders/{id}/track` | Owner `CUSTOMER` / `ADMIN` | SSE stream (`event: tracking`) with live status, rider location, online flag, `distance_km`, and `eta_minutes` |

- `PLACED -> ACCEPTED` requires `payment_status == PAID`.
- `ACCEPTED -> READY` inserts an `ORDER_READY` outbox event.
- `PICKED_UP -> DELIVERED` decrements the assigned rider's `active_orders`.
- `GET /api/orders/{id}/track` computes real ETA to restaurant pickup when `READY` with assigned rider coordinates; returns `eta_minutes: null` after `PICKED_UP` until delivery coordinates are added. Closes automatically on `DELIVERED`/`CANCELLED`.

## Payments
| Method | Endpoint | Auth | Purpose |
|---|---|---|---|
| `POST` | `/api/payments/webhook` | Public + HMAC-SHA256 | Process `payment.succeeded` / `payment.failed` idempotently |

Required header: `X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>`.

## Restaurants
| Method | Endpoint | Role | Purpose |
|---|---|---|---|
| `PUT` | `/api/restaurants/{userId}/location` | Owner `RESTAURANT` / `ADMIN` | Set/update pickup coordinates (`lat`, `lng`) |
| `GET` | `/api/restaurants/{userId}/location` | Owner `RESTAURANT` / `ADMIN` | Read current pickup coordinates |

## Riders & Dispatch Offers
| Method | Endpoint | Role | Purpose |
|---|---|---|---|
| `POST` | `/api/riders/{id}/location` | Owner `RIDER` / `ADMIN` | Persist GPS in PostgreSQL; after commit, update Redis GEO + refresh the 60s heartbeat TTL (best-effort) |
| `POST` | `/api/riders/{id}/heartbeat` | Owner `RIDER` / `ADMIN` | Refresh/restore Redis GEO membership and 60s TTL using last saved GPS (no DB write; repairs a missed cache update) |
| `GET` | `/api/riders/{id}/offers` | Owner `RIDER` / `ADMIN` | List active unexpired `PENDING` offers (`{ "offers": [{ "offer_id", "order_id" }] }`) |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | Owner `RIDER` / `ADMIN` | Atomically accept offer, assign rider, increment `active_orders`, and return the rider's undelivered accepted orders |

Successful acceptance response:
```json
{
  "accepted_offers": [
    {
      "offer_id": 101,
      "order_id": 21,
      "order_status": "READY",
      "total": 250.00
    }
  ]
}
```

`accepted_offers` includes orders in `READY` or `PICKED_UP`; delivered and cancelled orders are excluded. An empty list means the rider currently has no accepted, undelivered orders.

## AI Order Support
| Method | Endpoint | Role | Purpose |
|---|---|---|---|
| `POST` | `/api/support/ask` | Owner `CUSTOMER` / `ADMIN` | Ask an order question; the service loads the persisted order and tracking snapshot before generating a grounded answer |

Request:
```json
{
  "orderId": 123,
  "question": "Why has my order not been assigned to a rider?"
}
```

The response includes the generated answer, current persisted order/payment status, a deterministic delay classification, and available ETA/rider-online facts. The assistant is instructed not to invent missing status, location, or ETA values. Order ownership is checked before model input is built.

Configure `TOMATO_OPENAI_API_KEY` to enable generated answers. Optional settings: `TOMATO_OPENAI_MODEL` (default `gpt-4o-mini`) and `TOMATO_OPENAI_BASE_URL` (default `https://api.openai.com/v1`). Without a key, the endpoint returns HTTP 503; order and tracking APIs remain available.

## Evaluation Utility
| Method | Endpoint | Flag | Purpose |
|---|---|---|---|
| `POST` | `/api/eval/actors` | `TOMATO_EVAL_ENABLED=true` | Seed riders, restaurants (with pickup location), and customers with JWTs |

For the evaluator deployment, set `TOMATO_PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test` exactly so test events can be signed. This is a public test secret only; never reuse it for a real payment provider.
