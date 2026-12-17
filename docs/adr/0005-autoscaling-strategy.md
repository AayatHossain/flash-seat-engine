# 0005: Pre-scale from the sale calendar, and size the pod count to the database

- Status: accepted
- Date: 2026-12-17

## Context

A flash sale goes from no traffic to its peak in seconds and is over in a few minutes. Inventory and order
have two ways to add pods (`templates/autoscaling.yaml`):

- **Reactive:** KEDA drives an HPA on CPU, target 70% of the pod's request.
- **Pre-scaled:** inventory's sale calendar asks for 3 pods from 10 minutes before a sale until 15 minutes
  after it opens (`/internal/scaling/pre-scale`), on top of the CPU trigger.

We measured both against a fixed single pod on AKS (`deploy/aks/spike-experiment.sh`, results in
`loadtest/RESULTS.md` section 6): 3 nodes of 2 burstable vCPUs, a 400 buyers/s spike for about 140 s, each
setup run twice.

What we saw:

- **Reactive scaling arrives late.** The CPU reading lags by about a minute. The extra pods were ready 100 to
  110 s into a 140 s spike, so they helped for the last third of it, and while they joined under full load
  the hold p99 jumped to about 8 s for a few seconds.
- **Reactive scaling can remove pods mid-sale.** In one run the HPA still saw the warm-up's CPU, added pods
  before the sale, and its 5-minute scale-down window ran out a minute into the sale: it went from 3 pods to
  1 and back, 366 requests on the removed pods hung until the client gave up, and the hold p99 reached 11 s.
- **Pre-scaling had its pods ready four minutes early, but they did not help.** With 3 pods instead of 1,
  answered requests per second at the peak stayed the same (530 to 610 in every run), turned-away holds did
  not fall (44 to 49 per second with one pod, 61 to 62 with three), and the median hold time went from about
  310 ms to about 890 ms. The single pod never reached its
  2-CPU limit (it used 1 to 1.2 vCPU), and three pods used about 2.5 vCPU together for the same work.

Same throughput with more requests in flight means each request waits longer behind something the pods
share: the Postgres primary (which runs on a 100m CPU request and a 1 GiB disk next to everything else), the
single PgBouncer, or the nodes themselves. The extra pods' CPU comes from those same three nodes, which may be
why more pods made it slower rather than only no faster. Which part is the limit was not measured.

## Decision

- **Pre-scaling from the sale calendar is how the API tier scales for a sale.** It is the only option with
  pods ready when the sale opens, and the calendar holds them until well after the peak, so no stale reading
  can take them away. CPU scaling stays as a backstop for traffic the calendar does not know about.
- **The number of pre-scaled pods is set by what the database tier can serve, not by the expected crowd.**
  Pods beyond that only add waiting. On the current cluster one pod already reaches it, so a second pod is
  worth having for availability, not for speed. The chart keeps 3 as the upper limit for a cluster with a
  stronger database.
- **The next capacity work is on the shared tier, not the pods:** find which part limits it (Postgres CPU,
  its disk, or PgBouncer), then give that part more room, and only then raise the pre-scaled pod count.
- The 5-minute scale-down window stays. The experiment script now waits for the warm-up's CPU reading to fade
  before it raises the pod limit, so that runs start from the same state.

## Consequences

- A sale must be in the calendar to get extra pods in time. An unannounced spike is handled by CPU scaling,
  about two minutes late, and by load shedding until then.
- Idle pods are paid for from 10 minutes before a sale until 15 minutes after it. For a short, known sale this
  costs less than turning buyers away.
- These results are for a small cluster where the database shares three burstable nodes with everything
  else, and come from two runs per setup. Run-to-run noise is large (for example hold p50 of 324 ms and
  755 ms for the two reactive runs), so only differences far larger than that are claimed.
- The ranking can change once the shared tier has headroom: then extra pods should add throughput, and the
  same experiment should be run again.
