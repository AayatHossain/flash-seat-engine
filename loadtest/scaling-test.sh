#!/bin/sh
# Measures how the hold path scales: for each replica count, starts fresh containers on a clean database,
# warms them up, then raises the arrival rate step by step until the SLO (p99 < 200 ms, < 1% errors) breaks.
# Usage: loadtest/scaling-test.sh "1 3" "200 400 600 800" [seconds per run]
set -eu
REPLICA_COUNTS=${1:-"1 3"}
RATES=${2:-"200 400 600 800"}
SECONDS_PER_RUN=${3:-30}
SEATS=100000
cd "$(dirname "$0")/.."

storm() {
    # $1 = event, $2 = rate, $3 = duration, $4 = result name. Returns k6's exit code (non-zero = SLO broken).
    sh loadtest/run.sh hold-storm.js EVENT_ID="$1" SEATS="$SEATS" RATE="$2" DURATION="$3" RESULT_NAME="$4"
}

for replicas in $REPLICA_COUNTS; do
    echo "=== $replicas inventory and order replica(s)"
    sh loadtest/clean.sh
    # Fresh containers for every configuration, so each one starts equally cold.
    docker compose --profile apps up -d --wait --scale inventory="$replicas" --scale order="$replicas" > /dev/null 2>&1
    docker compose --profile apps up -d --wait --force-recreate --scale inventory="$replicas" --scale order="$replicas" \
        inventory order > /dev/null 2>&1
    # NGINX resolves replica addresses only when it loads its config, so reload it after scaling.
    docker compose exec -T nginx nginx -s reload > /dev/null 2>&1
    sleep 3

    # The JIT compiler needs a few thousand requests per replica before the hot path runs at full speed,
    # and compiling costs CPU. Every replica gets the same warm-up, so configurations are compared fairly.
    event=$(sh loadtest/seed-event.sh "$SEATS")
    storm "$event" $((150 * replicas)) 60s "warmup-$replicas" > /dev/null 2>&1 || true
    sh loadtest/clean.sh "$event"

    for rate in $RATES; do
        event=$(sh loadtest/seed-event.sh "$SEATS")
        echo "--- $rate buyers/s for ${SECONDS_PER_RUN}s"
        status=0
        output=$(storm "$event" "$rate" "${SECONDS_PER_RUN}s" "storm-${replicas}x-${rate}" 2>&1) || status=$?
        echo "$output" | grep -v '^time='
        sh loadtest/clean.sh "$event"
        if [ "$status" -ne 0 ]; then
            # Above capacity a replica runs out of memory (there is no load shedding yet), so higher rates
            # would only measure a dead service.
            echo "SLO broken at $rate buyers/s; stopping this configuration."
            break
        fi
    done
done
