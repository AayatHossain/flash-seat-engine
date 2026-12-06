# Shared by the autoscaling tests: records, every few seconds, each autoscaled service's pods (wanted/ready)
# and the signal behind them (CPU % of request for inventory and order, Kafka lag for the worker).
# Usage: . deploy/kind/timeline.sh

snapshot() {
    for name in inventory order worker; do
        pods=$(kubectl get deploy "$name" -o jsonpath='{.status.replicas}/{.status.readyReplicas}')
        case $name in
            worker) signal="lag $(kubectl get hpa keda-hpa-worker -o jsonpath='{.status.currentMetrics[0].external.current.averageValue}' 2>/dev/null)" ;;
            *) signal="cpu $(kubectl get hpa "keda-hpa-$name" -o jsonpath='{.status.currentMetrics[?(@.type=="Resource")].resource.current.averageUtilization}' 2>/dev/null)%" ;;
        esac
        printf '%s=%s (%s)  ' "$name" "$pods" "$signal"
    done
}

# start_timeline <file> [seconds between samples]: records in the background until the calling script exits.
start_timeline() {
    TIMELINE=$1
    : > "$TIMELINE"
    while :; do
        echo "$(date +%H:%M:%S)  $(snapshot)" >> "$TIMELINE"
        sleep "${2:-10}"
    done &
    RECORDER=$!
    trap 'kill $RECORDER 2>/dev/null' EXIT
}

note() {
    echo "$(date +%H:%M:%S)  $*" >> "$TIMELINE"
}

audit() {
    kubectl exec deploy/auditor -- wget -qO- --post-data= http://localhost:8084/audit/runs
    echo
}
