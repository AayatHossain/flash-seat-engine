#!/bin/sh
# Deletes load-test data from all three services, so every run starts from the same small database.
# Without it, holds left by earlier runs expire during later ones and the sweeper competes with the test.
# Usage: loadtest/clean.sh [event-id]     (no id: every event created by seed-event.sh)
set -eu
if [ $# -gt 0 ]; then
    FILTER="id = '$1'"
else
    FILTER="name = 'Load test'"
fi

query() {
    docker compose exec -T postgres psql -q -t -A -U "$1" -d "$2" -c "$3"
}

events=$(query inventory inventory "SELECT coalesce(string_agg(quote_literal(id::text), ','), 'NULL') FROM events WHERE $FILTER")

query tickets tickets "DELETE FROM tickets WHERE event_id IN ($events)"
query orders orders "DELETE FROM outbox WHERE aggregate_id IN (SELECT id::text FROM orders WHERE event_id IN ($events));
                     DELETE FROM orders WHERE event_id IN ($events)"
query inventory inventory "DELETE FROM seats WHERE event_id IN ($events);
                           DELETE FROM holds WHERE event_id IN ($events);
                           DELETE FROM events WHERE id IN ($events)"

for event in $(echo "$events" | tr -d "'" | tr ',' ' '); do
    docker compose exec -T redis redis-cli --scan --pattern "*$event*" | while read -r key; do
        docker compose exec -T redis redis-cli del "$key" > /dev/null
    done
done
