package com.flashseat.auditor.check;

import com.flashseat.auditor.check.Snapshot.PaidSeat;
import com.flashseat.auditor.check.Snapshot.SoldSeat;
import com.flashseat.auditor.check.Snapshot.Ticket;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.List;
import java.util.UUID;

/**
 * Reads sold seats, paid orders and tickets from the three services' databases (in production from the
 * read replica, so auditing never slows down a sale).
 * <p>
 * The auditor is the one deliberate exception to "services never read each other's tables": it is a
 * read-only reconciliation job, and its tests run the services' real migrations so it cannot drift silently.
 */
public class SnapshotReader {

    private final JdbcClient inventory;
    private final JdbcClient orders;
    private final JdbcClient tickets;

    public SnapshotReader(JdbcClient inventory, JdbcClient orders, JdbcClient tickets) {
        this.inventory = inventory;
        this.orders = orders;
        this.tickets = tickets;
    }

    /**
     * Reads in the opposite order of a sale (tickets, then orders, then inventory). Every ticket seen
     * then has its paid order visible, and every paid order its sold seat, so the reads themselves
     * cannot invent a mismatch; only real lag or real bugs remain.
     */
    public Snapshot read() {
        List<Ticket> issued = tickets.sql("SELECT event_id, seat_id, order_id FROM tickets")
                .query((row, n) -> new Ticket(
                        row.getObject("event_id", UUID.class), row.getString("seat_id"), row.getObject("order_id", UUID.class)))
                .list();

        List<PaidSeat> paid = orders.sql("""
                        SELECT o.event_id, seat, o.id, o.hold_id
                        FROM orders o, unnest(o.seat_ids) AS seat
                        WHERE o.status IN ('PAID', 'TICKETED')
                        """)
                .query((row, n) -> new PaidSeat(
                        row.getObject("event_id", UUID.class), row.getString("seat"),
                        row.getObject("id", UUID.class), row.getObject("hold_id", UUID.class)))
                .list();

        List<SoldSeat> sold = inventory.sql("SELECT event_id, seat_id, hold_id FROM seats WHERE status = 'SOLD'")
                .query((row, n) -> new SoldSeat(
                        row.getObject("event_id", UUID.class), row.getString("seat_id"), row.getObject("hold_id", UUID.class)))
                .list();

        return new Snapshot(sold, paid, issued);
    }
}
