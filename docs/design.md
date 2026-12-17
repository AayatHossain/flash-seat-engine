# Design

How Flash Seat Engine is built and why. The decisions behind it are recorded in [docs/adr](adr), and the
measurements in [loadtest/RESULTS.md](../loadtest/RESULTS.md).

## 1. Problem

A popular event goes on sale at a known time. Far more buyers arrive in the first minute than there are
seats, and most of them arrive in the same few seconds. The system has to sell the seats fairly and
correctly while that crowd hits it, and keep doing so when parts of it fail.

### Must always hold

1. **A seat is sold at most once.**
2. **A buyer is charged at most once** for an order, and a buyer who paid without getting their seats is
   refunded.
3. **Every paid seat gets exactly one ticket.**

These are checked by the auditor after every load and failure test, not just argued for.

### Should hold

- Seat holds answered with p99 under 200 ms at the planned admission rate.
- Under overload, buyers are turned away quickly (`503` with `Retry-After`) instead of waiting until a
  timeout; the system recovers on its own when the crowd thins.
- Any single pod, Kafka, Redis or the Postgres primary can die mid-sale without breaking the three rules
  above.
- Fairness: buyers are let in in the order they arrived.

### Out of scope

User accounts and login (the gateway is assumed to pass a checked `User-Id`), seat maps with pricing tiers,
real card payments (a fake provider with Stripe's shape stands in), and multiple regions.

## 2. Capacity estimate

For a large sale: **20,000 seats, 500,000 buyers**, most arriving in the first two minutes.

| Load | Estimate | How it is handled |
|---|---|---|
| Queue joins | 500,000 / 120 s ≈ **4,200 per second** at the peak | One atomic Redis script per join; no database |
| Queue status polls | 500,000 waiting, polling every 5 s ≈ **100,000 per second** | Position is computed from the clock (ADR 0003), so a poll is one Redis read. The heaviest load in the system; see section 9 |
| Event page views | Tens of thousands per second | Cached in Redis for 2 s, rebuilt by one request per event while the others wait (stampede protection) |
| Seat holds | Admitted buyers × attempts: **100 admitted/s × 1 to 3 tries ≈ 100 to 300 per second** | Postgres conditional updates. The waiting room's admit rate caps this load |
| Checkout | About 1 in 2 buyers who hold a seat pays: **≈ 50 per second**, each 4 calls | Order service + payment provider |
| Kafka events | About 3 per order: **≈ 150 per second** | 6 partitions, one ticket worker can keep up |
| Data per sale | 20,000 seats, at most a few hundred thousand holds, ≈ 10,000 orders, 20,000 tickets | Well under 100 MB; holds are partitioned by event |

The key point: **the waiting room turns an uncontrolled crowd into a write rate the operator chooses.**
The admit rate must be set below the measured hold capacity of the deployment. One copy of inventory on one
PC held p99 under 200 ms up to 800 buyers per second; the small cloud cluster levels off at about 230
holds per second (RESULTS.md sections 1 and 6). The default of 100 admitted per second leaves headroom on
both.

## 3. Architecture

```mermaid
flowchart LR
    B[Buyers] --> G[Gateway<br/>NGINX / Envoy]
    G --> INV[Inventory]
    G --> ORD[Order]
    INV <--> R[(Redis)]
    INV --> PGB[PgBouncer]
    ORD --> PGB
    PGB --> PG[(Postgres primary)]
    PG -. replication .-> PGR[(Read replica)]
    INV -- event pages --> PGR
    ORD -- confirm / release hold --> INV
    ORD <--> PAY[Payment provider]
    ORD -- outbox --> K[[Kafka]]
    K --> W[Ticket worker]
    W --> MAIL[Email]
```

| Service | Owns | Does |
|---|---|---|
| **Inventory** | `events`, `seats`, `holds` | Waiting room, admission tokens, rate limiting, seat holds, hold expiry, event pages, the sale calendar used for pre-scaling |
| **Order** | `orders`, `outbox`, `idempotency_keys`, `processed_webhook_events` | Orders, payments, webhooks, the checkout saga, refunds, the payment reconciler, publishing events |
| **Worker** | `tickets`, `inbox` | Issues tickets with QR codes and emails them; ignores repeated events |
| **Auditor** | nothing (reads the others, read-only role) | Compares the three databases and reports any broken rule |

Each service has its own database and never reads another service's tables; they talk through HTTP and
Kafka. Services keep no state in memory, so any copy can serve any request and copies can be added or killed
at will. A shared `platform` module gives every service the same load shedding.

## 4. Data model

**Inventory**

- `events(id, name, venue, starts_at, sale_opens_at)`
- `seats(event_id, seat_id, section, price_cents, status, hold_id, version)`, status `AVAILABLE`, `HELD`
  or `SOLD`. A `CHECK` constraint ties `status` to `hold_id`: a seat has a hold exactly when it is not
  available, so even buggy code cannot store an impossible seat.
- `holds(event_id, id, user_id, status, expires_at)`, status `ACTIVE`, `CONFIRMED`, `RELEASED` or
  `EXPIRED`. **Hash-partitioned by `event_id`** (4 partitions), so a huge sale does not slow other events and
  old events can be archived a partition at a time. A partial index on `expires_at WHERE status = 'ACTIVE'`
  keeps the expiry sweep cheap.

**Order**

- `orders(id, user_id, event_id, hold_id UNIQUE, seat_ids, status, amount_cents, payment_intent_id UNIQUE)`.
  `hold_id` is unique, so one hold can never become two orders even if a retry slips past the idempotency
  key.
- `outbox(id, aggregate_id, event_type, payload, published_at)`, written in the same transaction as the
  change it describes.
- `idempotency_keys(key, fingerprint, response, locked_until)`, `processed_webhook_events(event_id)`.

**Worker**

- `tickets(id, order_id, event_id, seat_id, user_id, code UNIQUE)`, unique per `(order_id, seat_id)`.
- `inbox(event_id)`, written in the same transaction as the ticket.

### Order states

```mermaid
stateDiagram-v2
    [*] --> HELD
    HELD --> PAYMENT_PENDING
    HELD --> CANCELLED
    HELD --> EXPIRED
    PAYMENT_PENDING --> PAID
    PAYMENT_PENDING --> CANCELLED
    PAYMENT_PENDING --> EXPIRED
    PAID --> TICKETED
    PAID --> REFUNDED
    TICKETED --> REFUNDED
    EXPIRED --> PAID: late payment, seats still free
    EXPIRED --> REFUNDED: late payment, seats gone
```

Allowed moves are a fixed table in `OrderStatus`, and every change is a conditional update
(`WHERE status = <expected>`), so when two deliveries race, exactly one wins and writes the event.

## 5. API

Public (through the gateway):

| Call | Service | What it does |
|---|---|---|
| `GET /events/{id}` | inventory | Event page and seat map, from the 2 s cache |
| `POST /events/{id}/queue` | inventory | Join the waiting room; returns the buyer's position |
| `GET /events/{id}/queue/me` | inventory | Position, and once admitted, a signed admission token |
| `POST /events/{id}/holds` | inventory | Hold up to 8 seats; needs the admission token |
| `GET`, `DELETE /events/{id}/holds/{holdId}` | inventory | Look at or give back a hold |
| `POST /orders` | order | Create an order from a hold; needs an `Idempotency-Key` |
| `POST /orders/{id}/pay` | order | Start the payment; returns the provider's payment intent |
| `POST /payments/webhook` | order | The provider's signed event: payment succeeded or failed |

Internal only (not routed by the gateway): inventory's `/internal/.../confirm` and `/release`, the
pre-scale endpoint read by KEDA, and the auditor's `/audit/runs`.

## 6. A purchase, step by step

```mermaid
sequenceDiagram
    participant B as Buyer
    participant I as Inventory
    participant O as Order
    participant P as Payment provider
    participant K as Kafka
    participant W as Worker
    B->>I: join queue
    I-->>B: position
    B->>I: status (until admitted)
    I-->>B: admission token
    B->>I: hold seats + token
    I-->>B: hold (10 min)
    B->>O: create order (Idempotency-Key)
    B->>O: pay
    O->>P: payment intent (key order-id)
    B->>P: pays
    P->>O: webhook: payment succeeded
    O->>I: confirm hold
    O->>O: PAID + OrderPaid in the outbox (one transaction)
    O->>K: publish OrderPaid
    K->>W: OrderPaid
    W->>W: ticket + inbox row (one transaction)
    W-->>B: ticket email
```

1. **Join.** A Redis Lua script gives each buyer one position, in arrival order; joining twice returns the
   same position.
2. **Admission.** Positions up to `seconds since opening × admit-per-second` are admitted. Every copy of the
   service computes the same answer from the clock, so there is no background job and no leader (ADR 0003).
   The admitted buyer gets an HMAC-signed token for that event, checked without any database call.
3. **Hold.** One transaction locks the requested seats in `seat_id` order and changes them from `AVAILABLE`
   to `HELD` with a conditional update. Fewer changed rows than requested means a seat was taken: the whole
   hold is rolled back and the buyer gets `409` (ADR 0001).
4. **Order.** Creating the order is idempotent: the same key and body replay the stored answer; the same key
   with a different body is refused.
5. **Payment.** The provider call carries the key `order-<id>`, so a retry cannot create a second payment.
6. **Webhook.** Signature and timestamp are checked (older than 5 minutes is refused). On success the order
   service asks inventory to confirm the hold (`SOLD`), then marks the order `PAID` and writes `OrderPaid` to
   the outbox in one transaction. Repeated webhooks are answered from `processed_webhook_events`.
7. **Ticket.** The outbox publisher sends events to Kafka, keyed by order id so one order's events stay in
   order, and marks them sent only after Kafka confirms. The worker writes the ticket and the inbox row in one
   transaction and emails the ticket.

### When things go differently

- **The hold expires before payment.** The expiry sweeper (one copy at a time, through a Postgres advisory
  lock, using database time) releases the seats. If payment then arrives and the seats are still free, the
  order is completed; if they were sold to someone else, the buyer is refunded (`EXPIRED → REFUNDED`) rather
  than given other seats (ADR 0002).
- **The webhook never arrives.** Every minute, the payment reconciler asks the provider about orders that have
  waited over 2 minutes in `PAYMENT_PENDING`, and finishes the paid ones exactly as the webhook would have.
  Unpaid ones stay pending; their hold expires and the seats go back on sale.
- **A step fails halfway.** Nothing is caught and hidden. The webhook answers with an error, the provider
  delivers it again, and the saga continues from where it stopped, because every step is safe to repeat.

## 7. How the three rules are enforced

| Rule | Enforced by | Backed up by |
|---|---|---|
| Seat sold at most once | Conditional update in one transaction (ADR 0001) | `CHECK` constraint on `seats`; confirm and release are idempotent; tests where 200 buyers race for one seat (exactly one wins) and overlapping requests never deadlock |
| Charged at most once | Idempotency keys on our API and on every provider call; unique `hold_id` and `payment_intent_id`; processed webhook ids | Late payments refunded with key `refund-<id>`; refunds are also idempotent |
| One ticket per paid seat | Outbox in the same transaction as `PAID`; at-least-once publishing; inbox in the same transaction as the ticket | Unique `(order_id, seat_id)` on tickets; dead-letter topic for events that keep failing |
| All three, end to end | **The auditor**, which compares the three databases after a grace period that covers the reconciler | Run after every load and failure test |

## 8. Failure handling

| Failure | What happens | Tested |
|---|---|---|
| A service copy dies | Requests in flight on it fail; the others carry on; Kubernetes replaces it | Local and AKS |
| Order copy dies mid-checkout | The provider retries the webhook, or the reconciler finds the payment | Local and AKS |
| Ticket worker dies | Events wait in Kafka; tickets arrive after the restart | Local and AKS |
| Kafka dies | Events wait in the outbox and are published when it is back; its data is on a persistent disk | Local and AKS (found and fixed a lost-data bug on AKS) |
| Redis dies | Queue joins answer `503` at once; event pages fall back to the database; the rate limiter fails open | Local and AKS |
| Postgres primary dies | CloudNativePG promotes the replica (54 s on AKS); requests during the switch fail, and the provider resends webhooks that failed | AKS |
| Duplicate or reordered webhooks | Conditional status updates and processed-event ids make repeats harmless | Local and AKS |
| Overload | Each copy works on at most a fixed number of requests and answers the rest `503` + `Retry-After` at once; database waits are capped at 2 s | Local (2.4× capacity) |

## 9. Scaling

- **Stateless services** scale out on Kubernetes. For a sale they are scaled **ahead of time** from the sale
  calendar, because CPU-based scaling arrives too late for a two-minute spike (ADR 0005).
- **The database** is the shared part. Measured on the small cloud cluster, adding API copies stopped helping
  at about 230 holds per second, and pod placement mattered more than pod count (RESULTS.md section 6).
- **Kafka** has 6 partitions, so up to 6 ticket consumers; KEDA scales the worker on consumer lag.
- **Biggest load at large scale: queue status polls.** At 500,000 waiting buyers this is about 100,000 Redis
  reads per second. Next steps would be to poll less often the further back a buyer is, push positions over
  server-sent events, and move to Redis Cluster.
- **At 100× the scale:** shard Postgres by event, give the database its own nodes and faster disks, put a CDN
  in front of event pages, run Kafka with three brokers, and pre-warm cluster nodes before announced sales.

## 10. Observability

- **Traces** (OpenTelemetry → Jaeger) follow one purchase across inventory, order, Kafka and the worker; the
  outbox carries the trace context to the worker.
- **Metrics** (Micrometer → Prometheus → Grafana): request rates and latencies per endpoint, admissions,
  holds placed and expired, seats held, event-page cache lookups, outbox backlog and the age of its oldest
  event, replica lag, payments reconciled, tickets issued, duplicate and dead-lettered events, connection
  pools, and the auditor's last verdict. Kafka consumer lag is read by KEDA.
- **The auditor** is the correctness signal: a report of sold, paid and ticketed seats and any rule broken.

## 11. Security

- Admission tokens and webhooks are signed with HMAC-SHA256 and compared in constant time; webhooks older
  than 5 minutes are refused, so a captured one cannot be replayed.
- The gateway routes only public paths; `/internal` and `/actuator` are unreachable from outside.
- No secrets in code or images. In the cloud, the chart generates passwords and keys on first install, and
  the deploy pipeline logs in to Azure with a federated identity instead of a stored secret.
- **Not built:** user login. The services trust a `User-Id` header that a real gateway would set after
  checking a login token.
