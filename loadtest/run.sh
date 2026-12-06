#!/bin/sh
# Runs a k6 script inside the Compose network, against NGINX, so no k6 install is needed.
# Usage: loadtest/run.sh hold-storm.js EVENT_ID=<id> SEATS=200000 RATE=300 RESULT_NAME=storm-300
# NETWORK=kind runs it next to the kind cluster instead (then pass BASE_URL=http://flash-seat-control-plane:30080).
set -eu
NETWORK=${NETWORK:-flash-seat-engine_default}
SCRIPT=${1:?usage: run.sh <script.js> [NAME=value ...]}
shift
# "pwd -W" gives a Windows path under Git Bash, which Docker Desktop needs for the volume mounts.
DIR=$(cd "$(dirname "$0")" && (pwd -W 2>/dev/null || pwd))

ENV_ARGS=""
for pair in "$@"; do
    ENV_ARGS="$ENV_ARGS -e $pair"
done

# shellcheck disable=SC2086
MSYS_NO_PATHCONV=1 docker run --rm --network "$NETWORK" \
    -v "$DIR:/scripts:ro" -v "$DIR/results:/results" \
    $ENV_ARGS grafana/k6:2.4.0 run --quiet "/scripts/$SCRIPT"
