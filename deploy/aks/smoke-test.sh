#!/bin/sh
# Checks a deployed cluster from the outside: a new event must be readable through the public
# load balancer, and the services' management endpoints must not be.
set -eu
cd "$(dirname "$0")/../.."

ADDRESS=""
for _ in $(seq 60); do
    ADDRESS=$(kubectl get gateway flash-seat -o jsonpath='{.status.addresses[0].value}')
    [ -n "$ADDRESS" ] && break
    sleep 5
done
[ -n "$ADDRESS" ] || { echo "The gateway got no public address" >&2; exit 1; }

EVENT=$(TARGET=k8s loadtest/seed-event.sh 10 | tr -d '[:space:]')
trap 'TARGET=k8s loadtest/clean.sh "$EVENT"' EXIT

# A new Azure load balancer can take a minute or two before it forwards traffic.
for _ in $(seq 30); do
    if curl -sf "http://$ADDRESS/events/$EVENT" | grep -q '"availableSeats":10'; then
        echo "OK: http://$ADDRESS/events/$EVENT shows 10 free seats"
        code=$(curl -s -o /dev/null -w '%{http_code}' "http://$ADDRESS/actuator/health")
        [ "$code" = 404 ] || { echo "/actuator is reachable from outside (HTTP $code)" >&2; exit 1; }
        exit 0
    fi
    sleep 10
done
echo "No working answer from http://$ADDRESS/events/$EVENT" >&2
exit 1
