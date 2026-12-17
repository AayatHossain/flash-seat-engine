#!/bin/sh
# After a sale, compares the three services' databases and proves that:
#   - no seat was sold twice,
#   - the seats Inventory marked SOLD are exactly the seats of the PAID orders,
#   - every sold seat got exactly one ticket.
# Exits 1 if anything does not add up.   Usage: loadtest/check-consistency.sh <event-id>
# TARGET=k8s (or kind) checks the cluster kubectl points at, instead of Docker Compose.
set -eu
EVENT=${1:?usage: check-consistency.sh <event-id>}

if [ "${TARGET:-compose}" != compose ]; then
    PRIMARY=$(kubectl get pod -l cnpg.io/instanceRole=primary -o name)
    query() {
        kubectl exec -i "$PRIMARY" -c postgres -- psql -q -t -A -U postgres -d "$2" -c "$3"
    }
else
    query() {
        docker compose exec -T postgres psql -q -t -A -U "$1" -d "$2" -c "$3"
    }
fi

paid_seats() {
    query orders orders "SELECT coalesce(sum(cardinality(seat_ids)), 0) FROM orders WHERE event_id = '$EVENT' AND status = 'PAID'"
}

tickets() {
    query tickets tickets "SELECT count(*) FROM tickets WHERE event_id = '$EVENT'"
}

# Tickets are issued asynchronously (outbox -> Kafka -> worker), so wait for them to catch up first.
waited=0
while [ "$(tickets)" != "$(paid_seats)" ] && [ "$waited" -lt 60 ]; do
    sleep 1
    waited=$((waited + 1))
done

sold=$(query inventory inventory "SELECT count(*) FROM seats WHERE event_id = '$EVENT' AND status = 'SOLD'")
sold_by_confirmed_hold=$(query inventory inventory "SELECT count(*) FROM seats s JOIN holds h ON h.event_id = s.event_id AND h.id = s.hold_id WHERE s.event_id = '$EVENT' AND s.status = 'SOLD' AND h.status = 'CONFIRMED'")
sold_list=$(query inventory inventory "SELECT md5(coalesce(string_agg(seat_id, ',' ORDER BY seat_id), '')) FROM seats WHERE event_id = '$EVENT' AND status = 'SOLD'")

paid=$(paid_seats)
paid_distinct=$(query orders orders "SELECT count(DISTINCT seat) FROM orders, unnest(seat_ids) AS seat WHERE event_id = '$EVENT' AND status = 'PAID'")
paid_list=$(query orders orders "SELECT md5(coalesce(string_agg(seat, ',' ORDER BY seat), '')) FROM orders, unnest(seat_ids) AS seat WHERE event_id = '$EVENT' AND status = 'PAID'")
order_statuses=$(query orders orders "SELECT string_agg(status || '=' || n, ' ' ORDER BY status) FROM (SELECT status, count(*) AS n FROM orders WHERE event_id = '$EVENT' GROUP BY status) t")

ticket_count=$(tickets)
ticket_seats=$(query tickets tickets "SELECT count(DISTINCT seat_id) FROM tickets WHERE event_id = '$EVENT'")
ticket_list=$(query tickets tickets "SELECT md5(coalesce(string_agg(seat_id, ',' ORDER BY seat_id), '')) FROM tickets WHERE event_id = '$EVENT'")

echo "Seats SOLD in inventory:          $sold (all by a confirmed hold: $sold_by_confirmed_hold)"
echo "Seats in PAID orders:             $paid (distinct: $paid_distinct)"
echo "Tickets issued:                   $ticket_count (distinct seats: $ticket_seats)"
echo "Orders by status:                 ${order_statuses:-none}"

failures=0
check() {
    if [ "$2" = "$3" ]; then
        echo "  ok    $1"
    else
        echo "  FAIL  $1 ($2 vs $3)"
        failures=$((failures + 1))
    fi
}
check "every sold seat belongs to a confirmed hold" "$sold" "$sold_by_confirmed_hold"
check "no seat is in two paid orders"              "$paid" "$paid_distinct"
check "sold seats = seats of paid orders"          "$sold_list" "$paid_list"
check "no seat has two tickets"                    "$ticket_count" "$ticket_seats"
check "every sold seat has a ticket"               "$sold_list" "$ticket_list"

[ "$failures" -eq 0 ] && echo "Consistent." || { echo "$failures check(s) failed."; exit 1; }
