package com.flashseat.order.api;

import com.flashseat.order.TestcontainersConfiguration;
import com.flashseat.order.api.CheckoutTestBeans.SwitchablePaymentGateway;
import com.flashseat.order.inventory.InventoryClient.ConfirmResult;
import com.flashseat.order.payment.PaymentReconciler;
import com.flashseat.order.payment.PaymentRequest;
import com.flashseat.order.payment.WebhookSignatureVerifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Orders whose payment webhook never arrived are finished by asking the provider directly. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, CheckoutTestBeans.class})
class PaymentReconciliationTest {

    @Autowired
    private PaymentReconciler reconciler;

    @Autowired
    private SwitchablePaymentGateway gateway;

    @Autowired
    private FakeInventoryClient inventory;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private WebhookSignatureVerifier signer;

    @Autowired
    private JdbcClient jdbc;

    @AfterEach
    void providerBackUp() {
        gateway.setDown(false);
    }

    @Test
    void paidOrderWhoseWebhookWasLostIsFinished() {
        PendingOrder order = pendingOrder(Duration.ofMinutes(5));
        gateway.buyerPaid(order.paymentIntentId());

        reconciler.reconcileStuckPayments();

        assertThat(statusOf(order)).isEqualTo("PAID");
        assertThat(inventory.confirmCalls(order.holdId())).isEqualTo(1);
        assertThat(eventsOf(order, "OrderPaid")).isEqualTo(1);
    }

    @Test
    void orderStillWaitingForTheBuyerIsLeftAlone() {
        PendingOrder order = pendingOrder(Duration.ofMinutes(5));

        reconciler.reconcileStuckPayments();

        assertThat(statusOf(order)).isEqualTo("PAYMENT_PENDING");
        assertThat(inventory.confirmCalls(order.holdId())).isZero();
    }

    @Test
    void recentOrderIsLeftToItsWebhook() {
        PendingOrder order = pendingOrder(Duration.ofSeconds(10));
        gateway.buyerPaid(order.paymentIntentId());

        reconciler.reconcileStuckPayments();

        assertThat(statusOf(order)).isEqualTo("PAYMENT_PENDING");
        assertThat(inventory.confirmCalls(order.holdId())).isZero();
    }

    @Test
    void paidOrderWhoseSeatsAreGoneIsRefunded() {
        PendingOrder order = pendingOrder(Duration.ofMinutes(5));
        gateway.buyerPaid(order.paymentIntentId());
        inventory.confirmWill(order.holdId(), ConfirmResult.EXPIRED);

        reconciler.reconcileStuckPayments();

        assertThat(statusOf(order)).isEqualTo("REFUNDED");
        assertThat(eventsOf(order, "OrderRefunded")).isEqualTo(1);
    }

    @Test
    void providerOutageLeavesTheOrderForTheNextRun() {
        PendingOrder order = pendingOrder(Duration.ofMinutes(5));
        gateway.buyerPaid(order.paymentIntentId());
        gateway.setDown(true);

        reconciler.reconcileStuckPayments();
        assertThat(statusOf(order)).isEqualTo("PAYMENT_PENDING");

        gateway.setDown(false);
        reconciler.reconcileStuckPayments();
        assertThat(statusOf(order)).isEqualTo("PAID");
    }

    @Test
    void webhookArrivingAfterReconciliationChangesNothing() throws Exception {
        PendingOrder order = pendingOrder(Duration.ofMinutes(5));
        gateway.buyerPaid(order.paymentIntentId());
        reconciler.reconcileStuckPayments();

        String payload = """
                {"id":"evt_%s","type":"payment_intent.succeeded","data":{"object":{"id":"%s"}}}
                """.formatted(UUID.randomUUID(), order.paymentIntentId());
        mvc.perform(post("/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Stripe-Signature", signer.signatureHeaderFor(payload, Instant.now()))
                        .content(payload))
                .andExpect(status().isOk());

        assertThat(statusOf(order)).isEqualTo("PAID");
        assertThat(inventory.confirmCalls(order.holdId())).isEqualTo(1);
        assertThat(eventsOf(order, "OrderPaid")).isEqualTo(1);
    }

    private record PendingOrder(UUID orderId, UUID holdId, String paymentIntentId) {
    }

    /** An order that started paying {@code waitingFor} ago and has heard nothing since. */
    private PendingOrder pendingOrder(Duration waitingFor) {
        UUID orderId = UUID.randomUUID();
        String paymentIntentId = gateway.createPayment(new PaymentRequest(orderId, 5000, "USD", "order-" + orderId)).id();
        PendingOrder order = new PendingOrder(orderId, UUID.randomUUID(), paymentIntentId);
        jdbc.sql("""
                        INSERT INTO orders (id, user_id, event_id, hold_id, seat_ids, status, amount_cents, currency,
                                            payment_intent_id, updated_at)
                        VALUES (:id, 'buyer', :eventId, :holdId, ARRAY['A-1'], 'PAYMENT_PENDING', 5000, 'USD',
                                :pi, now() - make_interval(secs => :waited))
                        """)
                .param("id", order.orderId())
                .param("eventId", UUID.randomUUID())
                .param("holdId", order.holdId())
                .param("pi", order.paymentIntentId())
                .param("waited", waitingFor.toSeconds())
                .update();
        return order;
    }

    private String statusOf(PendingOrder order) {
        return jdbc.sql("SELECT status FROM orders WHERE id = :id").param("id", order.orderId()).query(String.class).single();
    }

    private int eventsOf(PendingOrder order, String type) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE aggregate_id = :id AND event_type = :type")
                .param("id", order.orderId().toString())
                .param("type", type)
                .query(Integer.class)
                .single();
    }
}
