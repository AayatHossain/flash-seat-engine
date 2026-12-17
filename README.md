# Flash Seat Engine

A flash-sale ticketing backend: thousands of buyers rush for a limited number of seats in the same second.
It sells every seat **at most once**, charges every buyer **at most once**, and gives every paid seat a
ticket, even while its parts are being killed mid-sale. An independent auditor checks this after every
test instead of trusting it.

Java 25 · Spring Boot · PostgreSQL · Redis · Kafka · Docker · Kubernetes · Helm · Terraform · Azure (AKS) ·
GitHub Actions · OpenTelemetry · Prometheus · Grafana · k6

## Results

Every number comes from a real run; the full write-up with method and raw files is in
[loadtest/RESULTS.md](loadtest/RESULTS.md).

| What was tested | Result |
|---|---|
| 20,000 buyers for 2,000 seats in one sale (one PC) | **Exactly 2,000 sold**, no seat twice, a ticket for each; 94,789 requests at 1,412/s, 0 unexpected errors |
| Hold latency, one service copy (one PC) | p99 under 200 ms up to **800 buyers/s** (1,600 requests/s) |
| 2.4× past capacity with load shedding | Kept serving about **850 holds/s**, turned the rest away in milliseconds, 0 errors, recovered at once |
| Every part killed mid-sale on Azure Kubernetes | Back in **16 to 54 s**; after the Kafka fix below, no oversold seat, no double charge, no missing ticket |
| A spike of 400 buyers/s on Azure | Every audit consistent in all 10 runs since the fixes |
| Finding the cloud bottleneck | Measured it instead of guessing: pods were stacked on one node. One pod per node served **50% more holds** and sold twice the seats |

The failure tests also found real bugs, each fixed and then verified with the same test: Kafka on AKS lost
its data when its pod restarted (39 paid orders without a ticket), and a Redis outage hung requests for 10 s
instead of failing fast.

The cloud numbers are from 3 small burstable VMs (2 vCPUs each), and the local ones from one desktop
(Ryzen 5 5600G); both are stated with every table.

## How it works

```mermaid
flowchart LR
    B[Buyers / k6] --> G[Gateway<br/>NGINX locally<br/>Envoy on Kubernetes]
    G --> INV[Inventory<br/>waiting room, seat holds]
    G --> ORD[Order<br/>orders, payments]
    INV <--> R[(Redis<br/>queue, rate limit,<br/>page cache)]
    INV --> PGB[PgBouncer]
    ORD --> PGB
    PGB --> PG[(Postgres primary)]
    PG -. replication .-> PGR[(Read replica)]
    INV -- event pages --> PGR
    ORD -- confirm hold --> INV
    ORD <--> PAY[Payment provider<br/>+ webhooks]
    ORD -- outbox --> K[[Kafka]]
    K --> W[Ticket worker]
    W --> MAIL[Ticket email<br/>with QR code]
    AUD[Auditor] -. reads all databases .-> PG
```

1. **Waiting room.** Buyers join a queue in Redis and are admitted at a safe rate with a signed admission
   token. A rate limiter and load shedding (`503` + `Retry-After`) keep each copy of a service inside its
   capacity instead of letting it collapse.
2. **Seat hold.** Postgres decides who owns a seat with a single conditional update, so two buyers can never
   both win, however many service copies run. Holds expire after 10 minutes; one expiry sweeper runs at a
   time through a Postgres advisory lock.
3. **Checkout.** The order service runs a saga: create the order (an `Idempotency-Key` makes retries safe),
   take payment, and on the provider's webhook confirm the hold. A payment that arrives after the hold
   expired is refunded. A reconciler asks the provider about payments whose webhook never arrived.
4. **Tickets.** The order's events are written in the same transaction as the order (transactional outbox)
   and published to Kafka. Workers issue one ticket per paid seat, ignore repeated events, and park events
   that keep failing on a dead-letter topic.
5. **Auditor.** Compares inventory, orders and tickets: every sold seat paid for, no seat paid twice, every
   paid seat ticketed. Each test ends with its verdict.

Each service owns its own database and talks to the others only through HTTP and Kafka. The full design,
with the capacity estimate and data model, is in [docs/design.md](docs/design.md). Services keep no
state in memory, so Kubernetes can add and remove copies freely.

## Running in the cloud

The same Helm chart runs locally on kind and on **Azure Kubernetes Service**:

- **Terraform** in two stacks: a free foundation (state storage, deploy identity, budget alert) applied once,
  and the cluster, created for a test session and destroyed afterwards. A session costs about $1.
- **GitHub Actions** deploys with a federated identity: no password or key is stored anywhere.
- **CloudNativePG** runs Postgres with automatic failover; **KEDA** scales the ticket worker on Kafka lag.
- Inventory and order scale **ahead of a sale** from the sale calendar, because CPU-based autoscaling
  arrived 100 s into a 140 s spike in the measurements ([ADR 0005](docs/adr/0005-autoscaling-strategy.md)).
- k6 runs in Azure Container Instances, so the load generator does not share the cluster's CPU.

Runbook: [infra/README.md](infra/README.md).

## Design decisions

| ADR | Decision |
|---|---|
| [0001](docs/adr/0001-postgres-decides-seat-ownership.md) | Postgres decides who owns a seat, with one conditional update; never application memory or Redis |
| [0002](docs/adr/0002-orchestrated-checkout-saga.md) | Checkout is an orchestrated saga driven by the provider's webhooks |
| [0003](docs/adr/0003-waiting-room-admits-by-clock.md) | The waiting room admits buyers by the clock, not by a background job |
| [0004](docs/adr/0004-run-the-cloud-on-aks.md) | The cloud runs on AKS, created per test session |
| [0005](docs/adr/0005-autoscaling-strategy.md) | Pre-scale from the sale calendar, and size the pod count to the database |

## Run it locally

Needs Docker (about 8 GB of memory for the whole stack) and Java 25 for the tests.

```sh
docker compose --profile apps up -d --build      # services, Postgres, Redis, Kafka, NGINX, Grafana, Jaeger
./mvnw verify                                     # unit and integration tests (Testcontainers)

EVENT=$(sh loadtest/seed-event.sh 2000)           # a sale of 2,000 seats
sh loadtest/run.sh flash-sale.js EVENT_ID=$EVENT SEATS=2000 BUYERS=20000 VUS=100
sh loadtest/check-consistency.sh $EVENT           # the auditor's checks
sh loadtest/failure-test.sh                       # kill parts of the system mid-sale

sh deploy/kind/up.sh                              # the same system on Kubernetes (kind)
```

Grafana is on http://localhost:3000, Jaeger on http://localhost:16686, Mailpit (ticket emails) on
http://localhost:8025.

## Known limits

- **Payments go to a built-in fake provider** shaped like Stripe (payment intents, signed webhooks,
  refunds). A real Stripe adapter would implement the same interface.
- **No user accounts:** buyers are identified by the admission token, not by a login.
- Orders cut off by a crash mid-checkout stay in `HELD`; nobody is charged and the seat goes back on sale,
  but the order is not closed.
- On the cloud cluster, holds level off at about 230 per second however many copies run. The evidence points
  at Postgres' commit flush on its small disk, which is not yet proven.

## At 100× the scale

- **Shard Postgres by event**: one hot sale stays on one shard, and sales no longer compete for one primary.
- **A faster disk and a dedicated node pool** for the database, so commits are not limited by a small disk
  or by sharing CPU with the API pods (the two limits the cloud tests found).
- **Redis Cluster** for the waiting room and caches, and a **CDN** in front of event pages.
- **Node autoscaling** with pre-warmed capacity before announced sales, and a managed Kafka with three
  brokers instead of one.
