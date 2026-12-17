#!/bin/sh
# One run of the autoscaling experiment on AKS: the same flash-sale spike against
#   fixed      one pod each for inventory and order
#   reactive   inventory and order scale on CPU only
#   prescaled  they also scale on inventory's sale calendar, before the sale opens
# Each run starts from one pod each on a clean database, warms the services up with a small sale,
# then seeds a sale that opens OPENS_IN seconds later and starts the spike when it opens.
# k6 runs in Azure Container Instances (loadtest/run-aci.sh), so it takes no CPU from the cluster.
# Usage: deploy/aks/spike-experiment.sh <fixed|reactive|prescaled> <run name> [peak buyers per second]
set -eu
cd "$(dirname "$0")/../.."
. deploy/kind/timeline.sh
ARM=${1:?usage: spike-experiment.sh <fixed|reactive|prescaled> <run name> [peak]}
RUN=${2:?usage: spike-experiment.sh <fixed|reactive|prescaled> <run name> [peak]}
PEAK=${3:-300}
SEATS=20000
OPENS_IN=${OPENS_IN:-300}
GATEWAY=http://$(kubectl get gateway flash-seat -o jsonpath='{.status.addresses[0].value}')

# The cluster autoscaler must not add or remove nodes during a run, or the arms are not comparable
# (apply infra/terraform/cluster with -var min_nodes=3).
NODES=${NODES:-3}
if [ "$(kubectl get nodes --no-headers | wc -l | tr -d ' ')" != "$NODES" ]; then
    echo "Expected $NODES nodes; pin the node count first (terraform apply -var min_nodes=$NODES)" >&2
    exit 1
fi

# The release's own values (values-aks.yaml and the image tag), restored when the run ends.
BASE=$(mktemp)
helm get values flash-seat -o yaml > "$BASE"
restore() {
    helm upgrade flash-seat deploy/helm/flash-seat --reset-values -f "$BASE" --wait > /dev/null
    rm -f "$BASE"
}

# configure <max pods> <scale on the sale calendar>
configure() {
    helm upgrade flash-seat deploy/helm/flash-seat --reuse-values --wait \
        --set services.inventory.autoscaling.maxReplicas="$1" --set services.order.autoscaling.maxReplicas="$1" \
        --set services.inventory.autoscaling.preScale="$2" --set services.order.autoscaling.preScale="$2" \
        --set-string services.inventory.env.FLASHSEAT_WAITINGROOM_ADMITPERSECOND=100000 > /dev/null
}

# The autoscaler still sees the warm-up's CPU for about a minute. Raising the pod limit before that
# reading fades makes it add pods at once and remove them five minutes later, in the middle of the sale.
wait_for_quiet_cpu() {
    for name in inventory order; do
        until [ "$(kubectl get hpa "keda-hpa-$name" \
            -o jsonpath='{.status.currentMetrics[?(@.type=="Resource")].resource.current.averageUtilization}')" -lt 30 ]; do
            sleep 5
        done
    done
}

wait_for_one_pod_each() {
    until [ "$(kubectl get deploy inventory order -o jsonpath='{.items[*].status.replicas}')" = "1 1" ]; do
        sleep 5
    done
}

trap restore EXIT
TARGET=k8s loadtest/clean.sh
configure 1 false
wait_for_one_pod_each

# The first run after a big clean is slow (Postgres still holds the deleted rows), so warm up first.
WARM=$(TARGET=k8s loadtest/seed-event.sh "$SEATS" | tr -d '[:space:]')
loadtest/run-aci.sh spike.js BASE_URL="$GATEWAY" EVENT_ID="$WARM" SEATS="$SEATS" PEAK=100 HOLD_FOR=30s \
    RESULT_NAME="warmup-$RUN" > /dev/null || true
TARGET=k8s loadtest/clean.sh
wait_for_quiet_cpu

case $ARM in
    fixed) ;;
    reactive) configure 3 false ;;
    prescaled) configure 3 true ;;
    *) echo "unknown arm: $ARM" >&2; exit 1 ;;
esac

start_timeline "loadtest/results/spike-$RUN-timeline.txt" 5
# start_timeline sets its own exit trap; this one also stops the recorder.
trap 'kill $RECORDER 2>/dev/null; restore' EXIT
note "nodes at start: $(kubectl get nodes --no-headers | wc -l)"
OPENS_AT=$(($(date +%s) + OPENS_IN))
EVENT=$(TARGET=k8s loadtest/seed-event.sh "$SEATS" "$OPENS_IN" | tr -d '[:space:]')
note "$ARM: event $EVENT seeded, sale opens in ${OPENS_IN}s"
(sleep $((OPENS_AT - $(date +%s))); note "sale opens, spike starts (peak $PEAK buyers/s)") &

# Container Instances takes a minute or two to start k6, so start it early; k6 waits for the opening.
sleep $((OPENS_AT - 150 - $(date +%s)))
note "starting k6 in Container Instances"
loadtest/run-aci.sh spike.js BASE_URL="$GATEWAY" EVENT_ID="$EVENT" SEATS="$SEATS" PEAK="$PEAK" \
    START_AT="$OPENS_AT" RESULT_NAME="spike-$RUN" K6_OUT="csv=/results/spike-$RUN.csv.gz" \
    > "loadtest/results/spike-$RUN-summary.txt" || echo "k6 reported failed thresholds"
note "spike over"
note "nodes at end: $(kubectl get nodes --no-headers | wc -l)"

# How long the pods of this run took from being created to being ready, and where they ran.
for pod in $(kubectl get pods -l 'app in (inventory,order)' -o name); do
    note "$(kubectl get "$pod" -o jsonpath='{.metadata.name} on {.spec.nodeName} created {.metadata.creationTimestamp} ready {.status.conditions[?(@.type=="Ready")].lastTransitionTime}')"
done

# Tickets and lost webhooks are finished asynchronously; wait until nothing is left in the auditor's
# grace period, so the verdict is about the final state and not about work still in flight.
for attempt in $(seq 1 60); do
    report=$(audit)
    echo "$report" | grep -q '"pendingMismatches":0' && break
    sleep 5
done
note "audit: $report"
