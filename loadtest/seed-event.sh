#!/bin/sh
# Creates an event with N seats. By default its sale opened a day ago, so every buyer is admitted at once.
# Prints the new event's id.   Usage: loadtest/seed-event.sh <seats> [sale opens in N seconds]
# TARGET=k8s (or kind) seeds the Postgres primary of the cluster kubectl points at, instead of Docker Compose.
set -eu
SEATS=${1:?usage: seed-event.sh <seats> [opens in seconds]}
OPENS_IN=${2:--86400}

if [ "${TARGET:-compose}" != compose ]; then
    PRIMARY=$(kubectl get pod -l cnpg.io/instanceRole=primary -o name)
    PSQL="kubectl exec -i $PRIMARY -c postgres -- psql -U postgres"
else
    PSQL="docker compose exec -T postgres psql -U inventory"
fi

$PSQL -q -t -A -d inventory -v seats="$SEATS" -v opens_in="$OPENS_IN" <<'SQL'
WITH event AS (
    INSERT INTO events (id, name, venue, starts_at, sale_opens_at)
    VALUES (gen_random_uuid(), 'Load test', 'Load Test Arena', now() + interval '30 days',
            now() + make_interval(secs => :opens_in))
    RETURNING id
), seats AS (
    INSERT INTO seats (event_id, seat_id, section, price_cents)
    SELECT event.id, 'S-' || lpad(n::text, 6, '0'), 'S' || (n % 20), 7500
    FROM event, generate_series(1, :seats) AS n
)
SELECT id FROM event;
SQL
