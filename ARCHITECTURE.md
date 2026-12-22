# Architecture

One deployable Spring Boot application, split into layers and modules.

```
controller/   HTTP endpoints (auth, orders, payments, riders, offers, tracking, support, eval)
service/      business rules (OrderService, PaymentService, LocationService, DispatchService,
              TrackingService, SupportService, EvalService, AuthService)
repository/   Spring Data JPA repositories, including the locking queries
entity/       JPA entities and enums
dto/          request and response records, with validation annotations
security/     JWT creation and filter, rate limit filter, admin seeding
exception/    one error format for the whole API
config/       OpenAPI setup
```

```
 customer / restaurant / rider
            |  HTTP + JWT
            v
   controllers --> services --> PostgreSQL (orders, users, offers, jobs, payment events)
                       |
                       +--> Redis (rider GEO + last seen)
                       +--> Gemini (support only)

   status READY --(same transaction)--> dispatch_job row
   dispatch workers (3 threads) poll dispatch_job --> choose rider --> dispatch_offer row
   rider polls offers --> accept --> order.riderId set under row locks
   tracking service (every 2s) reads order + Redis --> SSE to subscribed customers
```

## Data model

PostgreSQL:

| Table            | Purpose                                                                                                       |
| ---------------- | ------------------------------------------------------------------------------------------------------------- |
| `app_user`       | all roles; riders have `capacity`; restaurants and customers have `lat`/`lng`                                 |
| `orders`         | status, total, paid flag, assigned `rider_id`, pickup and drop coordinates, `updated_at` (last status change) |
| `payment_event`  | processed webhook event ids (primary key = event id)                                                          |
| `dispatch_job`   | queue: one row per READY order that still needs a rider, with `run_at`                                        |
| `dispatch_offer` | an offer of one order to one rider, status PENDING / ACCEPTED / EXPIRED, `expires_at` = created + 30 s        |

Unique constraint `(customer_id, idempotency_key)` on `orders` makes order creation idempotent even when two
identical requests arrive at the same time: the loser gets a constraint violation and returns the winner's order.

Redis:

| Key           | Type       | Content                                    |
| ------------- | ---------- | ------------------------------------------ |
| `riders:geo`  | GEO set    | latest position of each rider              |
| `riders:seen` | sorted set | rider id with last ping time (ms) as score |

## Flows

**Order and payment.** The customer creates an order (PLACED). The payment provider calls the webhook. The
signature is checked with HMAC-SHA256 over `"<t>.<raw body>"` using a constant-time comparison, and the
timestamp must be within 5 minutes. Under a row lock on the order, a known event id returns `duplicate`, an
amount mismatch is rejected, and otherwise the event id is stored and `paid` becomes true. Because the event id
check and the insert happen under the same order lock, parallel deliveries of one event cannot both apply.

**Dispatch.** When the restaurant sets READY, the same transaction inserts a `dispatch_job`
(a transactional outbox, so no READY order is ever missed and nothing is enqueued for a rolled-back change).
Worker threads (default 3) run in a loop outside any HTTP request. One worker step, in one transaction:

1. `SELECT ... FOR UPDATE SKIP LOCKED` the next due job, so workers never take the same job.
2. Lock the order row. If it is no longer READY or already has a rider, delete the job.
3. If a PENDING offer is still valid, reschedule the job for its expiry. If it expired, mark it EXPIRED.
4. Ask Redis for online riders within the radius, nearest first (`GEOSEARCH`).
5. Remove riders already offered this order in the last 2 minutes. Compute each rider's load
   (assigned READY/PICKED_UP orders plus valid PENDING offers) and skip riders at capacity.
6. Lock the candidate rider row, count the load again, and create a `dispatch_offer` (30 s). Reschedule the job
   for the offer expiry, so an unaccepted offer moves to the next rider.
7. With no free rider, retry after 2 seconds (30 seconds once the order has waited 2 minutes).

**Accept.** One transaction: lock the order, then the rider, reload the offer, and require that the offer is
PENDING and not expired, the order is READY with no rider, and the rider is below capacity. Then set
`order.riderId` and mark the offer ACCEPTED. Accepting the same offer again returns the same order.

**Tracking.** A customer subscribing gets an immediate snapshot. A scheduled task every 2 seconds loads the
subscribed orders, reads rider position from Redis, computes the ETA, and sends one event per subscriber.
Dead connections are removed on the next send error.

## How double assignment is prevented

- `order.riderId` is only ever set in `accept`, and only while holding a pessimistic write lock on that order
  row (`SELECT ... FOR NO KEY UPDATE`) and after checking `riderId == null` and status READY. Two riders
  accepting at once are serialized by the lock; the second sees `riderId != null` and gets 409.
- Capacity is checked in `accept` while also holding a lock on the rider row, so two accepts of different
  orders by one rider cannot both pass the count check.
- The dispatcher also counts PENDING offers as load and re-checks under the rider lock, so it does not hand one
  rider more offers than capacity in the first place. Accept stays the final authority either way.
- Lock order is always job, then order, then rider (accept: order, then rider), so there are no lock cycles.
- Checked by `scripts/race-test.mjs` (each offer accepted twice in parallel) and by the simulator, which
  records every accept response and reports any order accepted by two riders and the highest rider load.

## What happens when a rider accepts after the timeout

An offer lives for 30 seconds (`expires_at`). `accept` compares `expires_at` with the current time while
holding the locks, so a late accept returns `409 Offer expired` and changes nothing, even if the worker has
not yet moved on. The worker marks the offer EXPIRED and offers the order to the next rider. If the order was
meanwhile accepted by someone else, the late accept also fails because the order has a rider. A late accept
therefore can never take an order away from the next rider. `scripts/race-test.mjs` tests the late case.

## How location writes scale

- A ping costs two O(log N) Redis commands (`GEOADD` and `ZADD`) and no database write, so the 5-second pings
  never touch PostgreSQL. 100 riders mean about 20 pings per second; a few thousand riders, about the size of
  one city at 50,000 orders per day, would be a few hundred per second, which a single Redis handles easily.
- Only the latest position is kept (the set is overwritten), so memory is proportional to the number of riders.
- Offline detection needs no timer: a rider whose last ping is older than 60 seconds is ignored by
  `isOnline` and by the nearest-rider query, which also deletes stale entries (`ZRANGEBYSCORE` then `ZREM`).
  Idle riders therefore cost nothing.
- If one Redis instance ever became the limit, the riders can be sharded by city or geohash cell, and pings
  can be batched through pipelining.

## Why these choices

- **Postgres as the dispatch queue.** The job is created in the same transaction as the READY status, and
  `SKIP LOCKED` gives safe parallel workers without another system. Redis is only used for location.
- **Row locks instead of optimistic retries.** Contention is per order and per rider and the critical sections
  are short, so blocking is simpler to reason about than retry loops.
- **SSE instead of WebSocket.** Tracking is one-way; SSE works through normal HTTP and needs no extra protocol.
- **AI only reads, and facts come from code.** The model cannot change data, tools are scoped to the caller,
  and a wrong-status answer is replaced by a database-built one. Delay reasons are rules, not model guesses.

## Failure modes

| Failure             | Effect                                                                                                  |
| ------------------- | ------------------------------------------------------------------------------------------------------- |
| Gemini down or slow | support answers from the fallback (5 s connect and 20 s read timeouts)                                  |
| Redis down          | location writes and dispatch fail; orders, payments and tracking snapshots without a rider keep working |
| App restart         | state is in Postgres and Redis; queued jobs continue after start; SSE clients must reconnect            |
| Worker exception    | the transaction rolls back, the job stays queued and is retried on the next cycle                       |

## Limitations and next steps

Real road ETA (routing service), push offers to riders (WebSocket or push notifications), database migrations
instead of `ddl-auto=update`, Redis-backed rate limiting and SSE fan-out for multiple instances, batching two
orders on one route and surge-aware assignment (not built), and a menu service so prices are not client-supplied.
