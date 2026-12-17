#!/bin/sh
# Records what the database tier is doing during a load test, to find which shared part limits it.
# Every few seconds: what Postgres' active queries are waiting for (disk, locks, CPU), the CPU of the
# busiest pods and of each node. Stop it with Ctrl+C or kill.
#
# Usage: deploy/aks/watch-database.sh <output file> [seconds between samples]
set -eu
OUT=$1
EVERY=${2:-5}
PRIMARY=$(kubectl get pod -l cnpg.io/instanceRole=primary -o name | head -1)

# "CPU" means the query is running, or waiting for a CPU, rather than for something inside Postgres.
WAITS="SELECT string_agg(waiting || '=' || n, ' ' ORDER BY n DESC) FROM (
         SELECT coalesce(wait_event_type || ':' || wait_event, 'CPU') AS waiting, count(*) AS n
         FROM pg_stat_activity
         WHERE state = 'active' AND backend_type = 'client backend' AND pid <> pg_backend_pid()
         GROUP BY 1) w"

while true; do
    now=$(date +%H:%M:%S)
    waits=$(kubectl exec "$PRIMARY" -c postgres -- psql -q -t -A -U postgres -c "$WAITS" 2>/dev/null || echo "?")
    # The busiest pods of the whole cluster, including the gateway and the AKS add-ons.
    pods=$(kubectl top pod -A --no-headers --sort-by=cpu 2>/dev/null | head -12 | awk '{ printf "%s=%s ", $2, $3 }')
    nodes=$(kubectl top node --no-headers 2>/dev/null | awk '{ printf "%s=%s ", substr($1, length($1) - 1), $3 }')
    echo "$now  waits: ${waits:-idle}" >> "$OUT"
    echo "$now  cpu: $pods" >> "$OUT"
    echo "$now  nodes: $nodes" >> "$OUT"
    sleep "$EVERY"
done
