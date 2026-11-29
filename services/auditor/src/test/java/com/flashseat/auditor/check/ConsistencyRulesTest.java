package com.flashseat.auditor.check;

import com.flashseat.auditor.check.Snapshot.PaidSeat;
import com.flashseat.auditor.check.Snapshot.SoldSeat;
import com.flashseat.auditor.check.Snapshot.Ticket;
import com.flashseat.auditor.check.Violation.Type;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ConsistencyRulesTest {

    private final UUID event = UUID.randomUUID();
    private final UUID hold = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();

    @Test
    void aCompleteSaleIsConsistent() {
        Snapshot snapshot = new Snapshot(
                List.of(sold("A-1", hold), sold("A-2", hold)),
                List.of(paid("A-1", order, hold), paid("A-2", order, hold)),
                List.of(ticket("A-1", order), ticket("A-2", order)));

        assertThat(ConsistencyRules.check(snapshot)).isEmpty();
    }

    @Test
    void seatSoldWithoutAPaidOrder() {
        Snapshot snapshot = new Snapshot(List.of(sold("A-1", hold)), List.of(), List.of());

        assertThat(types(snapshot)).containsExactly(Type.SOLD_WITHOUT_PAYMENT);
    }

    @Test
    void orderPaidButSeatNotSold() {
        Snapshot snapshot = new Snapshot(List.of(), List.of(paid("A-1", order, hold)), List.of(ticket("A-1", order)));

        assertThat(types(snapshot)).containsExactly(Type.PAID_WITHOUT_SEAT);
    }

    @Test
    void seatSoldThroughSomeoneElsesHoldIsCaughtFromBothSides() {
        UUID otherHold = UUID.randomUUID();
        Snapshot snapshot = new Snapshot(
                List.of(sold("A-1", otherHold)), List.of(paid("A-1", order, hold)), List.of(ticket("A-1", order)));

        assertThat(types(snapshot)).containsExactlyInAnyOrder(Type.SOLD_WITHOUT_PAYMENT, Type.PAID_WITHOUT_SEAT);
    }

    @Test
    void twoPaidOrdersForOneSeatIsADoubleCharge() {
        UUID secondOrder = UUID.randomUUID();
        Snapshot snapshot = new Snapshot(
                List.of(sold("A-1", hold)),
                List.of(paid("A-1", order, hold), paid("A-1", secondOrder, UUID.randomUUID())),
                List.of(ticket("A-1", order), ticket("A-1", secondOrder)));

        assertThat(types(snapshot)).contains(Type.DOUBLE_CHARGE, Type.PAID_WITHOUT_SEAT, Type.DUPLICATE_TICKET);
    }

    @Test
    void paidSeatWithoutATicket() {
        Snapshot snapshot = new Snapshot(List.of(sold("A-1", hold)), List.of(paid("A-1", order, hold)), List.of());

        assertThat(types(snapshot)).containsExactly(Type.PAID_WITHOUT_TICKET);
    }

    @Test
    void ticketForAnOrderThatIsNotPaid() {
        Snapshot snapshot = new Snapshot(List.of(), List.of(), List.of(ticket("A-1", order)));

        assertThat(types(snapshot)).containsExactly(Type.TICKET_WITHOUT_PAYMENT);
    }

    @Test
    void sameSeatNumberInDifferentEventsIsNotConfused() {
        UUID otherEvent = UUID.randomUUID();
        UUID otherHold = UUID.randomUUID();
        UUID otherOrder = UUID.randomUUID();
        Snapshot snapshot = new Snapshot(
                List.of(sold("A-1", hold), new SoldSeat(otherEvent, "A-1", otherHold)),
                List.of(paid("A-1", order, hold), new PaidSeat(otherEvent, "A-1", otherOrder, otherHold)),
                List.of(ticket("A-1", order), new Ticket(otherEvent, "A-1", otherOrder)));

        assertThat(ConsistencyRules.check(snapshot)).isEmpty();
    }

    private List<Type> types(Snapshot snapshot) {
        return ConsistencyRules.check(snapshot).stream().map(Violation::type).toList();
    }

    private SoldSeat sold(String seat, UUID holdId) {
        return new SoldSeat(event, seat, holdId);
    }

    private PaidSeat paid(String seat, UUID orderId, UUID holdId) {
        return new PaidSeat(event, seat, orderId, holdId);
    }

    private Ticket ticket(String seat, UUID orderId) {
        return new Ticket(event, seat, orderId);
    }
}
