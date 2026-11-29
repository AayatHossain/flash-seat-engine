package com.flashseat.auditor.check;

import com.flashseat.auditor.check.Snapshot.PaidSeat;
import com.flashseat.auditor.check.Snapshot.SeatKey;
import com.flashseat.auditor.check.Snapshot.SoldSeat;
import com.flashseat.auditor.check.Snapshot.Ticket;
import com.flashseat.auditor.check.Violation.Type;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The business rules every finished sale must satisfy, checked seat by seat across the three databases.
 * Pure logic with no database access, so each rule is easy to test on its own.
 */
public final class ConsistencyRules {

    private ConsistencyRules() {
    }

    public static List<Violation> check(Snapshot snapshot) {
        Map<SeatKey, SoldSeat> sold = snapshot.soldSeats().stream()
                .collect(Collectors.toMap(seat -> new SeatKey(seat.eventId(), seat.seatId()), Function.identity()));
        Map<SeatKey, List<PaidSeat>> paid = groupBySeat(snapshot.paidSeats(), seat -> new SeatKey(seat.eventId(), seat.seatId()));
        Map<SeatKey, List<Ticket>> tickets = groupBySeat(snapshot.tickets(), ticket -> new SeatKey(ticket.eventId(), ticket.seatId()));

        List<Violation> violations = new ArrayList<>();
        sold.forEach((seat, sale) -> {
            boolean paidThroughThisHold = paid.getOrDefault(seat, List.of()).stream()
                    .anyMatch(order -> order.holdId().equals(sale.holdId()));
            if (!paidThroughThisHold) {
                violations.add(violation(Type.SOLD_WITHOUT_PAYMENT, seat, "sold through hold " + sale.holdId()));
            }
        });

        paid.forEach((seat, orders) -> {
            if (orders.size() > 1) {
                violations.add(violation(Type.DOUBLE_CHARGE, seat, "paid by orders " + orderIds(orders)));
            }
            SoldSeat sale = sold.get(seat);
            for (PaidSeat order : orders) {
                if (sale == null || !sale.holdId().equals(order.holdId())) {
                    violations.add(violation(Type.PAID_WITHOUT_SEAT, seat, "order " + order.orderId()));
                }
                boolean ticketed = tickets.getOrDefault(seat, List.of()).stream()
                        .anyMatch(ticket -> ticket.orderId().equals(order.orderId()));
                if (!ticketed) {
                    violations.add(violation(Type.PAID_WITHOUT_TICKET, seat, "order " + order.orderId()));
                }
            }
        });

        tickets.forEach((seat, issued) -> {
            if (issued.size() > 1) {
                violations.add(violation(Type.DUPLICATE_TICKET, seat, issued.size() + " tickets"));
            }
            for (Ticket ticket : issued) {
                boolean paidByItsOrder = paid.getOrDefault(seat, List.of()).stream()
                        .anyMatch(order -> order.orderId().equals(ticket.orderId()));
                if (!paidByItsOrder) {
                    violations.add(violation(Type.TICKET_WITHOUT_PAYMENT, seat, "order " + ticket.orderId()));
                }
            }
        });
        return violations;
    }

    private static <T> Map<SeatKey, List<T>> groupBySeat(List<T> rows, Function<T, SeatKey> key) {
        Map<SeatKey, List<T>> grouped = new HashMap<>();
        for (T row : rows) {
            grouped.computeIfAbsent(key.apply(row), k -> new ArrayList<>()).add(row);
        }
        return grouped;
    }

    private static String orderIds(List<PaidSeat> orders) {
        return orders.stream().map(order -> order.orderId().toString()).collect(Collectors.joining(", "));
    }

    private static Violation violation(Type type, SeatKey seat, String detail) {
        return new Violation(type, seat.eventId(), seat.seatId(), detail);
    }
}
