#!/bin/sh
# Pushes one replica far past its capacity, then checks that it recovers. Unlike scaling-test.sh it does
# not stop when the SLO breaks: the point is to see how the service fails and whether it comes back.
# Usage: loadtest/overload-test.sh "800 1200 1600 2400" [seconds per run]
set -eu
RATES=${1:-"800 1200 1600 2400"}
SECONDS_PER_RUN=${2:-30}
SEATS=100000
cd "$(dirname "$0")/.."

storm() {
    sh loadtest/run.sh hold-storm.js EVENT_ID="$1" SEATS="$SEATS" RATE="$2" DURATION="$3" RESULT_NAME="$4" 2>&1 \
        | grep -v '^time=' || true
}

sh loadtest/clean.sh
docker compose --profile apps up -d --wait --scale inventory=1 --scale order=1 > /dev/null 2>&1
docker compose --profile apps up -d --wait --force-recreate --scale inventory=1 --scale order=1 inventory order > /dev/null 2>&1
docker compose exec -T nginx nginx -s reload > /dev/null 2>&1
sleep 3

event=$(sh loadtest/seed-event.sh "$SEATS")
storm "$event" 150 60s overload-warmup > /dev/null
sh loadtest/clean.sh "$event"

for rate in $RATES 200; do
    if [ "$rate" = 200 ]; then
        echo "--- recovery: 200 buyers/s right after the overload"
    else
        echo "--- $rate buyers/s for ${SECONDS_PER_RUN}s"
    fi
    event=$(sh loadtest/seed-event.sh "$SEATS")
    storm "$event" "$rate" "${SECONDS_PER_RUN}s" "overload-$rate"
    sh loadtest/clean.sh "$event"
done
