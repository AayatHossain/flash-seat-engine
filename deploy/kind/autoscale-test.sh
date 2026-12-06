#!/bin/sh
# Runs a flash sale against the kind cluster and records how inventory and order scale out on CPU,
# then keeps recording until they have scaled back in, and asks the auditor for a verdict.
# Usage: deploy/kind/autoscale-test.sh [seats] [buyers]     Timeline: loadtest/results/autoscale-timeline.txt
set -eu
cd "$(dirname "$0")/../.."
. deploy/kind/timeline.sh
SEATS=${1:-10000}
BUYERS=${2:-30000}
COOLDOWN=${COOLDOWN:-600}

start_timeline loadtest/results/autoscale-timeline.txt

EVENT=$(TARGET=kind loadtest/seed-event.sh "$SEATS" | tr -d '[:space:]')
note "sale starts: event $EVENT, $SEATS seats, $BUYERS buyers"

# k6 exits non-zero when a threshold fails; the timeline and audit are still worth having, so carry on.
NETWORK=kind loadtest/run.sh flash-sale.js BASE_URL=http://flash-seat-control-plane:30080 \
    EVENT_ID="$EVENT" SEATS="$SEATS" BUYERS="$BUYERS" VUS=150 BROWSE_RATE=150 BROWSE_DURATION=120s \
    RESULT_NAME=autoscale-sale || echo "k6 reported failed thresholds"

note "sale over, watching scale-in for ${COOLDOWN}s"
sleep "$COOLDOWN"
audit
cat "$TIMELINE"
