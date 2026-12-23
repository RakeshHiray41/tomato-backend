# Tomato Live: order dispatch and live tracking backend

Spring Boot 4 (Java 21) backend for a food delivery service: ordering, payments, rider location,
dispatch to the nearest free rider, live tracking with ETA, and an AI support assistant.

- Live URL: https://tomato-backend-vwdz.onrender.com
- API docs (Swagger UI): https://tomato-backend-vwdz.onrender.com/docs
- Health: `/actuator/health`
- Design and concurrency notes: see [ARCHITECTURE.md](ARCHITECTURE.md)

## Stack

| Part | Choice |
|---|---|
| App | Java 21, Spring Boot 4, Maven, one deployable with clear packages |
| Database | PostgreSQL (Supabase) |
| Location store | Redis (Upstash): GEO set plus a last-seen sorted set |
| Queue | Postgres table `dispatch_job`, read with `FOR UPDATE SKIP LOCKED` |
| Realtime | Server-Sent Events |
| AI | Google Gemini (function calling), with a database-only fallback |
| Docs | springdoc-openapi at `/docs` |

## Run locally

Requirements: JDK 21, a PostgreSQL database, a Redis instance (`rediss://` or `redis://`).

```
mvn spring-boot:run
```

Configuration is read from environment variables:

| Variable | Purpose | Default |
|---|---|---|
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | PostgreSQL (JDBC URL) | required |
| `REDIS_URL` | Redis connection URL | required |
| `JWT_SECRET` | HMAC key for JWT, at least 32 characters | required |
| `EVAL_ENABLED` | enables `POST /api/eval/actors` (test hook) | `false` |
| `WEBHOOK_SECRET` | payment webhook signing secret | `whsec_aiopen_r2_test` |
| `GEMINI_API_KEY`, `GEMINI_MODEL` | AI support; without a key the fallback answer is used | empty, `gemini-3.8-flash` |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | creates an admin user at startup if both are set | empty |
| `app.dispatch-radius-km` | search radius for riders | `5` |
| `app.dispatch-workers` | parallel dispatch workers | `3` |
| `PORT` | HTTP port | `8080` |

Tables are created by Hibernate (`ddl-auto=update`). There are no migrations yet.

## Roles and errors

Roles: `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`. Authentication is a JWT in `Authorization: Bearer <token>`.
Admin users cannot self-register; they come from `ADMIN_EMAIL` / `ADMIN_PASSWORD`.

All errors use one format:

```json
{ "error": { "code": "CONFLICT", "message": "Cannot move from PLACED to DELIVERED" } }
```

## API

| Method and path | Who | Notes |
|---|---|---|
| `POST /api/auth/register` | public | `{email, password, role}`; role is CUSTOMER, RESTAURANT or RIDER |
| `POST /api/auth/login` | public | returns `{id, token}` |
| `POST /api/orders` | customer | header `Idempotency-Key` required; body `{restaurantId, items[{name, quantity, price}], dropLat?, dropLng?}` |
| `GET /api/orders/:id` | customer, restaurant, assigned rider, admin | returns `{id, status, total, riderId}` |
| `POST /api/orders/:id/status` | by role | body `{status}`; see state machine |
| `GET /api/orders/:id/track` | same as GET order | Server-Sent Events, see below |
| `POST /api/payments/webhook` | provider | signed, see below |
| `POST /api/riders/:id/location` | the rider | body `{lat, lng}` |
| `GET /api/riders/:id/location` | the rider | `{online, lat, lng}` |
| `GET /api/riders/:id/offers` | the rider | `{"offers":[{"offer_id","order_id"}]}` |
| `POST /api/riders/:id/offers/:offerId/accept` | the rider | returns the order, or 409 |
| `POST /api/support/ask` | customer, admin | `{question, orderId?}` |
| `GET /api/support/delays` | admin | active orders that are late, with the reason |
| `POST /api/eval/actors` | test hook | only when `EVAL_ENABLED=true` |

### Order state machine

```
PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED
```

| Move | Allowed for |
|---|---|
| ACCEPTED | the order's restaurant, only after payment succeeded |
| READY | the order's restaurant |
| PICKED_UP, DELIVERED | the rider assigned to the order |
| CANCELLED | customer while PLACED; restaurant until READY; admin until PICKED_UP |

Any other move returns `409`. A role that may not do a move returns `403`.
Order creation is idempotent per `(customer, Idempotency-Key)`: the same key and body returns the same
order, the same key with a different body returns `409`.

### Payment webhook

`POST /api/payments/webhook`, body `{"id", "type": "payment.succeeded", "data": {"order_id", "amount"}}`,
header `X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>`.

- Bad or missing signature, or a timestamp more than 5 minutes old: `401`.
- Amount different from the order total: `400`. Cancelled order: `409`.
- The same event `id` delivered again: `200 {"status":"duplicate"}` and nothing changes.
- Only a verified, new event marks the order paid. A restaurant cannot accept before that.

### Live tracking (SSE)

`GET /api/orders/:id/track` with the customer's bearer token.
The stream sends an `update` event immediately, again as soon as the order status changes, and otherwise every 2 seconds:

```json
{ "orderId": "...", "status": "READY", "riderId": "...", "riderOnline": true,
  "riderLocation": {"lat": 18.52, "lng": 73.85}, "etaSeconds": 420 }
```

The stream closes after DELIVERED or CANCELLED. A browser `EventSource` cannot send headers; use a
fetch-based SSE client with the `Authorization` header.

ETA is an estimate: straight-line distance at 20 km/h from the rider to the restaurant (or to the customer
after pickup), plus restaurant to customer, with a 15 minute preparation allowance before READY.

### AI support

`POST /api/support/ask` `{"question": "Where is my order?"}`. Gemini may only call two tools,
`get_my_orders` and `get_order_status`; both read the database and are limited to the caller's own orders.
The response always contains the real order facts:

```json
{ "answer": "...", "source": "ai", "orders": [ { "order_id": "...", "status": "PLACED",
  "delayed": false, "delay_reason": "PAYMENT_PENDING", "minutes_in_status": 3 } ] }
```

If the model fails, does not call a tool, or writes a status that is not in the data, the answer is built
from the database instead (`"source": "fallback"`). Delay reasons are classified by rules in code, from the
order stage and how long it has been there: `PAYMENT_PENDING`, `RESTAURANT_NOT_ACCEPTED`, `KITCHEN_PREPARING`,
`NO_RIDER_ASSIGNED`, `WAITING_FOR_PICKUP`, `IN_TRANSIT`, `RIDER_OFFLINE`, `DELIVERED`, `CANCELLED`.
`GET /api/support/delays` lists late active orders for ops.

### Test hook

`POST /api/eval/actors` with `{"riders", "restaurants", "customers", "near": {"lat","lng"}, "rider_capacity"}`
creates users and returns `{id, token}` for each. Restaurants are placed at `near`, customers about 1 km away.
Keep `EVAL_ENABLED=false` in a real production system. It is `true` on the live demo so that automated tests can create users.

## Tests and simulator

Scripts need Node.js 18 or newer and run against any deployment (`BASE_URL` defaults to `http://localhost:8080`).

| File | What it checks |
|---|---|
| `scripts/race-test.mjs` | 5 riders with capacity 2 and 15 orders, every offer accepted twice at the same moment: exactly 10 assigned, nobody over capacity; a late accept after 30 seconds gets 409 |
| `scripts/track-test.mjs` | SSE events, rider location, ETA drops as the rider comes closer, stream closes on delivery, other customers get 403 |
| `scripts/support-test.mjs` | AI support returns real status and a delay reason, other customers get 403 |
| `scripts/simulator.mjs` | 100 riders moving and 300 orders (`RIDERS`, `ORDERS`, `SPREAD_SECONDS`, `POLL_MS`); reports double assignments, peak rider load, errors and assignment time |
| `postman/` | Postman collection for all endpoints; run with `npx newman run <file>` |

```
node scripts/race-test.mjs
BASE_URL=<deployed-url> node scripts/simulator.mjs
```

Simulator results, 100 riders (capacity 2) and 300 orders over 100 seconds:

| Check | Laptop, local app (Singapore database) | Live on Render free plan (0.1 CPU) |
|---|---|---|
| Orders created | 300 | 300 |
| Orders assigned | 298 | 222 |
| Orders delivered | 294 | 211 |
| Double assignments | 0 | 0 |
| Highest load carried by one rider | 2 (capacity 2) | 2 (capacity 2) |
| Server errors | 0 | 0 |
| Median / p95 time to assignment | 71 s / 115 s | 96 s / 135 s |

Safety held in both runs: no order was given to two riders and no rider went over capacity.
Speed is limited by hardware, not by locking. The live service runs on the free plan with 0.1 CPU and the
simulator sends about 80 requests per second to it; the local run adds about 150 ms to every database call.
On a larger instance next to the database, assignment should be much faster; this has not been measured.
`race-test.mjs`, `track-test.mjs` and `support-test.mjs` pass against the live service.

## Bonus features

- Rate limiting: 30 requests per minute per IP on `/api/auth/*` and `/api/support/ask` (in memory, per instance).
- Not implemented: batching two orders on one route, surge-aware assignment.

## Deployment

Deployed on Render (free web service, Singapore) from the `Dockerfile` in this repo. The database is Supabase
PostgreSQL and Redis is Upstash, both in Singapore. A free Render service sleeps after 15 minutes without
traffic, so an uptime monitor calls `/actuator/health/liveness` every 5 minutes to keep it running. The first
request after a restart can take about a minute.

## Known limitations

- Item prices come from the request because there is no menu service.
- Riders poll `GET /offers`; offers are not pushed.
- SSE subscribers and the rate limiter live in memory, so they are per instance. Tracking still gives correct
  data on every instance because each one reads shared state.
- ETA uses straight-line distance, not road routing.
- The live deployment is a free instance with 0.1 CPU. It is correct under load but slow; the free plan can also restart the service at any time.
- No database migrations, no refresh tokens, no payment refunds.