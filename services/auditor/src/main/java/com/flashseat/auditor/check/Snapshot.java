package com.flashseat.auditor.check;

import java.util.List;
import java.util.UUID;

/** What each service's database says about sold seats, read at (almost) the same moment. */
public record Snapshot(List<SoldSeat> soldSeats, List<PaidSeat> paidSeats, List<Ticket> tickets) {

    /** Inventory: a seat in status SOLD, and the hold it was sold through. */
    public record SoldSeat(UUID eventId, String seatId, UUID holdId) {
    }

    /** Orders: one seat of an order that has been paid. */
    public record PaidSeat(UUID eventId, String seatId, UUID orderId, UUID holdId) {
    }

    /** Tickets: one issued ticket. */
    public record Ticket(UUID eventId, String seatId, UUID orderId) {
    }

    /** Identifies a seat across all three databases. */
    public record SeatKey(UUID eventId, String seatId) {
    }
}
