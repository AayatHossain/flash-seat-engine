# Load and failure test results

Measured on 2026-11-29 (load tests), 2026-11-30 (failure tests) and 2026-12-06 (autoscaling on Kubernetes). Every number below comes from a real run of the scripts in this folder or in `deploy/kind`.

## Setup

- **Machine:** AMD Ryzen 5 5600G (6 cores, 12 threads), 16 GB RAM, Windows 11.
- **Docker Desktop** (WSL 2 VM with 12 CPUs and 7.7 GB RAM). Everything runs in this one VM:
  Postgres primary and replica, PgBouncer, Redis, Kafka, NGINX, the services, Prometheus, Grafana, Jaeger and k6 itself.
- Each service replica is limited to **2 CPUs and 512 MB**, like a small Kubernetes pod.
- JVM: Java 25, G1, heap = 50% of the container. Trace sampling 10% (`TRACING_SAMPLE_RATE=0.1`).
- k6 2.4.0 runs inside the Compose network and calls NGINX, the public entrance.

## 1. Hold path: 1 vs 3 replicas

`scaling-test.sh` starts fresh containers on a clean database for each configuration and warms every
replica up with the same volume (60 s at 150 buyers/s per replica). It then raises the arrival rate until
the SLO breaks. One buyer = join the waiting room + hold one random seat out of 100,000 (2 requests).
Each rate runs for 30 s against a fresh event, and the data is deleted afterwards.

SLO: 99% of holds answered within 200 ms, under 1% errors.

| Buyers/s | 1 replica: hold p50 / p99 | errors | 3 replicas: hold p50 / p99 | errors |
|---:|---|---:|---|---:|
| 200  | 3.4 ms / 7.4 ms  | 0% | – | – |
| 400  | 3.4 ms / 8.9 ms  | 0% | 4.5 ms / 20.0 ms | 0% |
| 600  | 3.7 ms / 21.8 ms | 0% | – | – |
| 800  | 11.1 ms / 78.0 ms | 0% | 6.1 ms / 99.8 ms | 0% |
| 1000 | 1.9 s / 10 s (timeouts) | **76%** | 9.4 ms / 550 ms | **0%** |

The waiting-room join (Redis) stayed fast throughout: p99 under 30 ms whenever the service was healthy.

**What this shows**

- One replica meets the SLO up to **800 buyers/s (1,600 requests/s)**.
- On this one machine, three replicas do **not** triple that. The SLO breaks between 800 and 1,000 buyers/s
  in both setups, so the limit is most likely something they share: the single Postgres primary (in an
  earlier 3-replica run at 800 buyers/s it used about 120% CPU) and the one VM that also runs k6. This was
  not profiled further. Adding replicas only helps until a shared part is the bottleneck. Spreading the
  work over more machines is the Kubernetes and EKS step.
- What three replicas do change is **how the system fails**. At 1,000 buyers/s one replica collapsed:
  requests queued up, the JVM ran out of heap, and the replica stopped answering, including after the
  load ended. Three replicas served every request, only slower.

## 2. A whole flash sale

`flash-sale.js` with 2 replicas each: **20,000 buyers** (100 at a time) rush for **2,000 seats**, trying up
to 3 random seats each, while a crowd loads the event page 200 times per second. 80% of the winners pay;
the rest give their seat back, so it can be sold again.

| Step | Requests | p50 | p95 | p99 |
|---|---:|---:|---:|---:|
| queue join | 20,000 | 6.7 ms | 87.3 ms | 224.6 ms |
| hold | 56,322 | 50.8 ms | 181.8 ms | 335.6 ms |
| event page | 11,967 | 43.8 ms | 278.6 ms | 397.4 ms |
| order | 2,000 | 313.3 ms | 916.3 ms | 1,299.7 ms |
| pay | 2,000 | 323.6 ms | 853.1 ms | 1,258.1 ms |
| webhook | 2,000 | 298.8 ms | 858.5 ms | 1,278.2 ms |
| release | 500 | 202.0 ms | 514.9 ms | 657.7 ms |

94,789 requests at 1,412 per second, **0 unexpected errors**. 53,822 hold attempts lost the race (409:
seat taken), as expected when 10 buyers want each seat.

**Consistency check** (`check-consistency.sh`, comparing all three databases after the sale):

```
Seats SOLD in inventory:          2000 (all by a confirmed hold: 2000)
Seats in PAID orders:             2000 (distinct: 2000)
Tickets issued:                   2000 (distinct seats: 2000)
  ok    every sold seat belongs to a confirmed hold
  ok    no seat is in two paid orders
  ok    sold seats = seats of paid orders
  ok    no seat has two tickets
  ok    every sold seat has a ticket
Consistent.
```

Exactly 2,000 seats sold, no seat sold twice, and every sale got its ticket.

## 3. Overload with load shedding

Each replica now works on at most 100 requests at once and answers the rest at once with
`503 Service Unavailable`, `Retry-After: 1` and `"code": "overloaded"`. Waiting for a database connection is
capped at 2 s (was 30 s). `overload-test.sh` then pushed **one** replica far past its capacity, without
stopping when the SLO broke, and finished with a normal load to see whether it recovered.

| Buyers/s | Held seats per second | Turned away (503) | Unexpected errors | Hold p99 |
|---:|---:|---:|---:|---:|
| 800  | 697 | 630    | 0% | 201 ms |
| 1000 | 857 | 292    | 0% | 129 ms |
| 1200 | 842 | 6,919  | 0% | 279 ms |
| 1600 | 861 | 18,206 | 0% | 208 ms |
| 2400 | 629 | 51,128 | 0% | 577 ms |
| 200 (right after) | – | 0 | 0% | 19 ms |

Held seats per second = successful holds ÷ 30 s. Before load shedding, the same replica collapsed at 1,000
buyers/s with 76% errors and never recovered.

- The replica keeps doing useful work at about **850 holds per second** and turns the excess away in
  milliseconds, instead of queueing it until the heap is full.
- **No unexpected errors at any rate**, up to 2.4× the old collapse point.
- **It recovers immediately:** right after the overload, 200 buyers/s ran at p99 19 ms.
- No out-of-memory errors. The heap peaked at 135 MB of 256 MB, and requests in flight never passed 100.
- At 2,400 buyers/s the waiting-room join also slowed (p99 848 ms) and some joins were turned away. The cap
  covers every API request on the replica, so a flood of joins competes with holds for the same 100 places.

## 4. Failure tests

`failure-test.sh` runs a sale (6,000 buyers for 600 seats, 50 at a time, plus 100 event-page views per
second). It breaks one part of the system 10 s into the sale and brings it back 25 s later. When everything
has settled, it asks the **consistency auditor** (which compares inventory, orders and tickets) for its
verdict, and checks again with `check-consistency.sh`. The simulated payment provider resends a webhook
that was not answered with 200, up to 3 times, as real providers do.

| Fault | Unexpected errors seen by buyers | Final state | Auditor |
|---|---|---|---|
| Every webhook delivered twice | 1 of 31,402 | 600 paid, 600 tickets | consistent |
| One inventory replica killed (`kill -9`) | 23 of 30,809 (0.07%), requests in flight on that replica | 599 paid, 1 order left in HELD | consistent |
| One order replica killed | 2 of 30,859, payments in flight | 598 paid, 2 orders left in HELD | consistent |
| Both ticket workers killed | 0 | 600 paid; tickets arrived after the restart | consistent |
| Kafka killed | 0 | 600 paid; events waited in the outbox, then all arrived | consistent |
| Postgres read replica stopped | 0 | 600 paid; event pages read from the primary (p99 2.0 s) | consistent |
| Redis stopped (before the fix below) | **38%**: event pages and queue joins timed out after 10 s | 597 paid | consistent |
| Redis stopped (after the fix) | 0; 5,479 queue joins got an instant 503 "queue unavailable, retry in 2 s" | 382 paid (buyers in the test do not retry) | consistent |

**No fault produced an oversold seat, a double charge or a missing ticket.**

What the failure tests found:

- **A Redis outage hung requests for 10 s.** While Redis is down, the Redis client queues every command
  until Redis is back (or 60 s pass). So the event page's database fallback and the rate limiter's
  fail-open only kicked in after NGINX had already timed out. **Fixed:** Redis calls now fail at once while
  Redis is disconnected (and time out after 500 ms otherwise). Queue joins answer `503` with `Retry-After`,
  because queue positions only exist in Redis and there is no fair fallback.
- **Orders abandoned mid-checkout stay in HELD.** When a crash killed a buyer's payment request, the hold
  later expired and the seat went back on sale, so nobody was charged and nothing is inconsistent. But the
  order itself is never moved to EXPIRED. **Open:** inventory needs to publish "hold expired" events, as
  noted in ADR 0002.
- One hold out of 31,402 in the duplicate-webhook run got an unexpected error. It did not repeat and was not
  investigated.

## 5. Autoscaling on Kubernetes

The same system on a one-node kind cluster (same machine, Docker VM with 6.9 GB RAM): HPAs scale inventory
and order on CPU (target 70% of the 250m request, 1 to 3 pods), and KEDA scales the ticket worker on the
`ticket-worker` group's Kafka lag (50 events per pod, 1 to 2 pods: 6 partitions, 3 consumers per pod).
k6 runs next to the cluster and calls the Envoy gateway. Timelines record pod counts every 10 s.

**Sale on CPU** (`deploy/kind/autoscale-test.sh 10000 30000`, timeline in `results/autoscale-timeline.txt`):

| Time after start | inventory | order | worker |
|---|---|---|---|
| 0 s | 1 pod | 1 | 1 |
| 30 s (CPU 415% of request) | **3** | 1 | 1 |
| 65 s | 3 | **3** | 1 (lag never above 1) |
| sale over at 2 min | 3 | 3 | 1 |
| +5 min | 3 | 2 | 1 |
| +8.5 min (from the HPA events; the timeline stopped at +8 min) | 2 | 1 | 1 |
| +11 min, when the next test started | still 2 | 1 | 1 |

- Scale-out took about 30 s from the first busy sample. Scale-in waits for 5 calm minutes (the HPA default),
  and short CPU blips after the sale restarted that wait, so inventory took 8.5 minutes to give back a pod.
- One node is far too small for 30,000 buyers in 2 minutes: inventory shed 41,364 requests with 503, so
  only 656 buyers got a hold. This run shows scaling, not capacity.
- **The auditor found 2 seats SOLD whose orders were still PAYMENT_PENDING.** Their webhooks took 2.0–2.3 s:
  order waits 2 s for inventory's confirm, inventory confirmed after that, and the test's fake provider gave
  up after 3 attempts in 3 s. Re-sending the two webhooks, as a real provider keeps doing for days, made both
  orders PAID with tickets and the audit consistent (85 sold / 85 paid / 85 tickets). See the table below.
- 131 holds on the surviving inventory pod got a 500 instead of a 503 when the connection pool was empty
  (the logs of the pods scaled away are gone). Fixed afterwards, see the table below.

**Worker on Kafka lag** (`deploy/kind/worker-backlog-test.sh 1500`, `results/worker-backlog-timeline.txt`):
the worker is paused at 0 pods, as if it were down, while 1,500 buyers each try for a seat and pay.

| Time | What happened |
|---|---|
| 0 s | worker paused; sale starts |
| 39 s | sale over: 1,226 holds, 1,226 checkouts, 0 errors (hold p99 420 ms); worker released |
| +20 s | lag 300 per pod (KEDA caps the lag at partitions × threshold) → worker **2 pods** |
| +42 s | lag 0: the backlog is drained |
| +5.5 min | inventory 3 → 1, order 3 → 1, worker 2 → 1 |

Audit afterwards: **consistent, 1,311 sold / 1,311 paid / 1,311 tickets** (both sales together).

## Problems the load tests found

| Problem | Effect | Status |
|---|---|---|
| Order waits 2 s for inventory to confirm a paid hold; under overload inventory confirms later | Seat SOLD but order left PAYMENT_PENDING until the provider's next webhook retry | Fixed: heals on the provider's retry (verified), and a reconciliation job now asks the provider about orders stuck over 2 minutes (ADR 0002) |
| An empty connection pool inside a transaction throws `CannotCreateTransactionException`, which is not mapped | 500 instead of 503 "overloaded" (131 holds in section 5) | Fixed: inventory and order answer 503 with Retry-After for both exceptions |
| In a 512 MB container the JVM picks the single-threaded **Serial** garbage collector | Stop-the-world pauses took about 4% of the time and showed up as p99 spikes | Fixed: G1 is set in the Dockerfile |
| Heap allowed to take 75% of the container | JVM internals (about 125 MB) left no headroom; a replica ran out of memory | Fixed: heap is 50% |
| No limit on requests in flight (virtual threads accept everything) | Above capacity, requests queue until the heap is full, and the replica never recovers | Fixed: load shedding (section 3) |
| Holds left by earlier runs expired during later runs | The sweeper competed with the test and results got worse run after run | Fixed: every run cleans up after itself |
| Checkout steps (order, pay, webhook) are slow under load: p50 about 300 ms | Not yet explained. One earlier trace showed 56 ms of a 76 ms order → inventory call spent outside inventory (the NGINX hop) | Open: to investigate |

## Reproduce

```sh
docker compose --profile apps up -d --build
export TRACING_SAMPLE_RATE=0.1        # set before starting the apps
sh loadtest/scaling-test.sh "1 3" "200 400 600 800 1000" 30
sh loadtest/overload-test.sh "800 1000 1200 1600 2400" 30
sh loadtest/failure-test.sh            # all scenarios, or name some: inventory-crash redis-outage

EVENT=$(sh loadtest/seed-event.sh 2000)
sh loadtest/run.sh flash-sale.js EVENT_ID=$EVENT SEATS=2000 BUYERS=20000 VUS=100
sh loadtest/check-consistency.sh $EVENT
sh loadtest/clean.sh

# Kubernetes (kind): cluster, operators, autoscalers and the system, then the two autoscaling tests
sh deploy/kind/up.sh
sh deploy/kind/autoscale-test.sh 10000 30000
sh deploy/kind/worker-backlog-test.sh 1500
```
