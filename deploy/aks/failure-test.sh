#!/bin/sh
# The failure tests of loadtest/failure-test.sh, on AKS: kills one part of the system in the middle of
# a live sale, lets Kubernetes bring it back, then asks the auditor whether any seat was oversold,
# double charged or left without a ticket. k6 runs in Azure Container Instances (loadtest/run-aci.sh).
#
# Usage: deploy/aks/failure-test.sh [scenario ...]
# Scenarios: inventory-crash order-crash worker-crash kafka-crash redis-crash postgres-failover duplicate-webhooks
set -eu
SCENARIOS=${*:-"inventory-crash order-crash worker-crash kafka-crash redis-crash postgres-failover duplicate-webhooks"}
SEATS=600
BUYERS=6000
FAULT_AFTER=10
cd "$(dirname "$0")/../.."
GATEWAY=http://$(kubectl get gateway flash-seat -o jsonpath='{.status.addresses[0].value}')

field() {
    echo "$2" | grep -o "\"$1\":[a-z0-9]*" | head -1 | cut -d: -f2
}

audit() {
    kubectl exec deploy/auditor -- wget -qO- --post-data= http://localhost:8084/audit/runs 2>/dev/null || true
}

# Tickets, refunds and retries finish asynchronously. Wait until the auditor has nothing left in its
# grace period, so the verdict is about the final state and not about work still in flight.
final_audit() {
    report=""
    for attempt in $(seq 1 60); do
        report=$(audit)
        if [ -n "$report" ] && [ "$(field pendingMismatches "$report")" = 0 ]; then
            break
        fi
        sleep 5
    done
    violations=$(echo "$report" | grep -o '"type":"[A-Z_]*"' | cut -d'"' -f4 | sort | uniq -c | tr '\n' ' ')
    echo "Auditor: consistent=$(field consistent "$report") sold=$(field soldSeats "$report") paid=$(field paidSeats "$report") tickets=$(field tickets "$report") pending=$(field pendingMismatches "$report") ${violations:+violations: $violations}"
}

# A crash, not a polite shutdown: no grace period, so in-flight requests and transactions are cut off.
crash() {
    kubectl delete pod "$@" --grace-period=0 --force --wait=false > /dev/null 2>&1
}

break_it() {
    case "$1" in
        inventory-crash) crash -l app=inventory ;;
        order-crash) crash -l app=order ;;
        worker-crash) crash -l app=worker ;;
        kafka-crash) crash kafka-0 ;;
        redis-crash) crash -l app=redis ;;
        # CloudNativePG notices the lost primary and promotes the replica; the services reconnect through PgBouncer.
        postgres-failover) crash -l cnpg.io/instanceRole=primary ;;
        duplicate-webhooks) ;;
        *) echo "Unknown scenario $1" >&2; exit 2 ;;
    esac
}

wait_until_healthy() {
    kubectl rollout status deploy/inventory deploy/order deploy/worker deploy/redis --timeout=5m > /dev/null
    kubectl rollout status statefulset/kafka --timeout=5m > /dev/null
    kubectl wait cluster.postgresql.cnpg.io/postgres --for=condition=Ready --timeout=5m > /dev/null
}

# k6 in Container Instances takes about a minute to start, so the fault is timed from the first sold seat.
wait_for_sale_to_start() {
    until curl -s "$GATEWAY/events/$1" | grep -q '"availableSeats":' && \
          ! curl -s "$GATEWAY/events/$1" | grep -q "\"availableSeats\":$SEATS[,}]"; do
        sleep 2
    done
}

for scenario in $SCENARIOS; do
    echo "=== $scenario"
    wait_until_healthy
    TARGET=k8s loadtest/clean.sh
    event=$(TARGET=k8s loadtest/seed-event.sh "$SEATS" | tr -d '[:space:]')

    duplicates=false
    [ "$scenario" = duplicate-webhooks ] && duplicates=true
    loadtest/run-aci.sh flash-sale.js BASE_URL="$GATEWAY" EVENT_ID="$event" SEATS="$SEATS" BUYERS="$BUYERS" \
        VUS=50 BROWSE_RATE=100 BROWSE_DURATION=60s DUPLICATE_WEBHOOKS="$duplicates" \
        RESULT_NAME="aks-failure-$scenario" > "loadtest/results/aks-failure-$scenario.k6.txt" 2>&1 &
    sale=$!

    wait_for_sale_to_start "$event"
    sleep "$FAULT_AFTER"
    echo "[$(date +%T)] breaking: $scenario"
    broken_at=$(date +%s)
    break_it "$scenario"
    # Give the controllers a moment to notice, or the health check could pass before anything changed.
    sleep 10
    wait_until_healthy
    echo "[$(date +%T)] healthy again after $(($(date +%s) - broken_at)) s"

    wait "$sale" || true
    grep -v -E '^time=|Alive|Finished' "loadtest/results/aks-failure-$scenario.k6.txt" || true
    final_audit
    TARGET=k8s loadtest/check-consistency.sh "$event" | grep -E "Orders by status|FAIL|Consistent|failed" || true
done
