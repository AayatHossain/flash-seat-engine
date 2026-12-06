# Shared by the autoscaling tests: records, every 10 s, each autoscaled service's pod count and the signal
# behind it (CPU for inventory and order, Kafka lag for the worker).   Usage: . deploy/kind/timeline.sh

snapshot() {
    kubectl get hpa --no-headers -o custom-columns='NAME:.metadata.name,PODS:.status.currentReplicas,CPU:.status.currentMetrics[0].resource.current.averageUtilization,LAG:.status.currentMetrics[0].external.current.averageValue' \
        | sed 's/keda-hpa-//' \
        | awk '{ signal = ($3 != "<none>") ? "cpu " $3 "%" : "lag " $4; printf "%s=%s (%s)  ", $1, $2, signal }'
}

# start_timeline <file>: records in the background until the calling script exits.
start_timeline() {
    TIMELINE=$1
    : > "$TIMELINE"
    while :; do
        echo "$(date +%H:%M:%S)  $(snapshot)" >> "$TIMELINE"
        sleep 10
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
