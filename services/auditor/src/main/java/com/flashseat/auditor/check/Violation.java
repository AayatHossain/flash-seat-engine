package com.flashseat.auditor.check;

import java.util.UUID;

/** One broken rule for one seat. The key identifies the same problem across audit runs. */
public record Violation(Type type, UUID eventId, String seatId, String detail) {

    public enum Type {
        /** Inventory sold the seat, but no paid order owns it: a seat given away without payment. */
        SOLD_WITHOUT_PAYMENT,
        /** An order is paid, but inventory did not sell that seat to it: a buyer charged without a seat. */
        PAID_WITHOUT_SEAT,
        /** Two paid orders for the same seat: an oversell, and someone charged for nothing. */
        DOUBLE_CHARGE,
        /** A paid seat has no ticket. */
        PAID_WITHOUT_TICKET,
        /** A ticket exists for a seat its order did not pay for (for example after a refund). */
        TICKET_WITHOUT_PAYMENT,
        /** Two tickets for the same seat. */
        DUPLICATE_TICKET
    }

    public String key() {
        return type + "|" + eventId + "|" + seatId;
    }
}
