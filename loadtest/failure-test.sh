#!/bin/sh
# Breaks one part of the system in the middle of a live sale, brings it back, then asks the auditor
# whether any seat was oversold, double charged or left without a ticket.
#
# Usage: loadtest/failure-test.sh [scenario ...]
# Scenarios: inventory-crash order-crash worker-crash kafka-outage replica-outage redis-outage duplicate-webhooks
set -eu
SCENARIOS=${*:-"inventory-crash order-crash worker-crash kafka-outage replica-outage redis-outage duplicate-webhooks"}
SEATS=600
BUYERS=6000
FAULT_AFTER=10
FAULT_FOR=25
export TRACING_SAMPLE_RATE=${TRACING_SAMPLE_RATE:-0.1}
cd "$(dirname "$0")/.."

audit() {
    docker compose exec -T auditor wget -qO- --post-data= http://localhost:8084/audit/runs 2>/dev/null || true
}

field() {
    echo "$2" | grep -o "\"$1\":[a-z0-9]*" | head -1 | cut -d: -f2
}

# Tickets, refunds and retries finish asynchronously. Wait until the auditor has nothing left in its
# grace period, so the verdict is about the final state and not about work still in flight.
final_audit() {
    report=""
    for attempt in $(seq 1 36); do
        report=$(audit)
        if [ -n "$report" ] && [ "$(field pendingMismatches "$report")" = 0 ]; then
            break
        fi
        sleep 5
    done
    violations=$(echo "$report" | grep -o '"type":"[A-Z_]*"' | cut -d'"' -f4 | sort | uniq -c | tr '\n' ' ')
    echo "Auditor: consistent=$(field consistent "$report") sold=$(field soldSeats "$report") paid=$(field paidSeats "$report") tickets=$(field tickets "$report") pending=$(field pendingMismatches "$report") ${violations:+violations: $violations}"
}

break_it() {
    case "$1" in
        inventory-crash) docker kill flash-seat-engine-inventory-1 ;;
        order-crash) docker kill flash-seat-engine-order-1 ;;
        worker-crash) docker kill flash-seat-engine-worker-1 flash-seat-engine-worker-2 ;;
        kafka-outage) docker kill flash-seat-engine-kafka-1 ;;
        replica-outage) docker stop flash-seat-engine-postgres-replica-1 ;;
        redis-outage) docker stop flash-seat-engine-redis-1 ;;
        duplicate-webhooks) ;;
        *) echo "Unknown scenario $1" >&2; exit 2 ;;
    esac > /dev/null
}

bring_it_back() {
    docker compose --profile apps up -d --wait > /dev/null 2>&1 || true
    # A restarted replica may come back on a new address; NGINX only resolves addresses when it loads.
    docker compose exec -T nginx nginx -s reload > /dev/null 2>&1 || true
}

for scenario in $SCENARIOS; do
    echo "=== $scenario"
    sh loadtest/clean.sh
    bring_it_back
    event=$(sh loadtest/seed-event.sh "$SEATS")

    duplicates=false
    [ "$scenario" = duplicate-webhooks ] && duplicates=true
    sh loadtest/run.sh flash-sale.js EVENT_ID="$event" SEATS="$SEATS" BUYERS="$BUYERS" VUS=50 \
        BROWSE_RATE=100 BROWSE_DURATION=60s DUPLICATE_WEBHOOKS="$duplicates" RESULT_NAME="failure-$scenario" \
        > "loadtest/results/failure-$scenario.k6.txt" 2>&1 &
    sale=$!

    sleep "$FAULT_AFTER"
    echo "[$(date +%T)] breaking: $scenario"
    break_it "$scenario"
    sleep "$FAULT_FOR"
    bring_it_back
    echo "[$(date +%T)] restored"

    wait "$sale" || true
    grep -v '^time=' "loadtest/results/failure-$scenario.k6.txt"
    final_audit
    sh loadtest/check-consistency.sh "$event" | grep -E "Orders by status|FAIL|Consistent|failed" || true
done
