#!/bin/sh
# Creates an event with N seats whose sale opened a day ago, so every buyer is admitted at once.
# Prints the new event's id.   Usage: loadtest/seed-event.sh <seats>
set -eu
SEATS=${1:?usage: seed-event.sh <seats>}

docker compose exec -T postgres psql -q -t -A -U inventory -d inventory -v seats="$SEATS" <<'SQL'
WITH event AS (
    INSERT INTO events (id, name, venue, starts_at, sale_opens_at)
    VALUES (gen_random_uuid(), 'Load test', 'Load Test Arena', now() + interval '30 days', now() - interval '1 day')
    RETURNING id
), seats AS (
    INSERT INTO seats (event_id, seat_id, section, price_cents)
    SELECT event.id, 'S-' || lpad(n::text, 6, '0'), 'S' || (n % 20), 7500
    FROM event, generate_series(1, :seats) AS n
)
SELECT id FROM event;
SQL
