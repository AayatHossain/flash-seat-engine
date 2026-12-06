#!/bin/sh
# Shows the ticket worker scaling on Kafka lag. The worker is paused, as if it were down, while buyers
# pay for seats, so their events pile up in Kafka. Then it is released: KEDA sees the lag, adds a pod
# to drain the backlog and removes it again once the lag is gone. The auditor checks every ticket.
# Usage: deploy/kind/worker-backlog-test.sh [seats]     Timeline: loadtest/results/worker-backlog-timeline.txt
set -eu
cd "$(dirname "$0")/../.."
. deploy/kind/timeline.sh
SEATS=${1:-1500}
COOLDOWN=${COOLDOWN:-480}

start_timeline loadtest/results/worker-backlog-timeline.txt

kubectl annotate scaledobject worker autoscaling.keda.sh/paused-replicas=0 --overwrite > /dev/null
kubectl wait --for=delete pod -l app=worker --timeout 2m > /dev/null 2>&1 || true
note "worker paused at 0 pods"

EVENT=$(TARGET=kind loadtest/seed-event.sh "$SEATS" | tr -d '[:space:]')
note "sale starts: event $EVENT, $SEATS seats, one buyer per seat, everyone pays"
NETWORK=kind loadtest/run.sh flash-sale.js BASE_URL=http://flash-seat-control-plane:30080 \
    EVENT_ID="$EVENT" SEATS="$SEATS" BUYERS="$SEATS" PAY_SHARE=1 VUS=30 BROWSE_RATE=10 BROWSE_DURATION=10s \
    RESULT_NAME=worker-backlog-sale || echo "k6 reported failed thresholds"

note "sale over, worker released"
kubectl annotate scaledobject worker autoscaling.keda.sh/paused-replicas- > /dev/null
sleep "$COOLDOWN"
audit
cat "$TIMELINE"
