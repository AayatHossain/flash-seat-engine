package com.flashseat.order.payment;

import com.flashseat.order.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class FakePaymentGatewayTest {

    @Autowired
    private FakePaymentGateway gateway;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void sameIdempotencyKeyReturnsTheSamePayment() {
        PaymentRequest request = request(5_000, uniqueKey());
        int paymentsBefore = gateway.paymentCount();

        PaymentIntent first = gateway.createPayment(request);
        PaymentIntent again = gateway.createPayment(request);

        assertThat(again).isEqualTo(first);
        assertThat(first.id()).startsWith("pi_");
        assertThat(first.clientSecret()).startsWith(first.id() + "_secret_");
        assertThat(gateway.paymentCount() - paymentsBefore).isEqualTo(1);
    }

    @Test
    void differentKeysCreateDifferentPayments() {
        PaymentIntent a = gateway.createPayment(request(5_000, uniqueKey()));
        PaymentIntent b = gateway.createPayment(request(5_000, uniqueKey()));

        assertThat(a.id()).isNotEqualTo(b.id());
    }

    @Test
    void aPaymentWaitsUntilTheBuyerPays() {
        PaymentIntent payment = gateway.createPayment(request(5_000, uniqueKey()));
        assertThat(gateway.paymentStatus(payment.id())).isEqualTo(PaymentStatus.WAITING);

        assertThat(gateway.buyerPaid(payment.id())).isTrue();

        assertThat(gateway.paymentStatus(payment.id())).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(gateway.buyerPaid("pi_unknown")).isFalse();
        assertThatThrownBy(() -> gateway.paymentStatus("pi_unknown")).isInstanceOf(PaymentGatewayException.class);
    }

    @Test
    void reusingAKeyWithDifferentParametersIsRefused() {
        String key = uniqueKey();
        gateway.createPayment(request(5_000, key));

        assertThatThrownBy(() -> gateway.createPayment(request(9_999, key)))
                .isInstanceOf(PaymentGatewayException.class);
    }

    @Test
    void sameRefundKeyRefundsOnce() {
        PaymentIntent payment = gateway.createPayment(request(5_000, uniqueKey()));
        int refundsBefore = gateway.refundCount();

        String first = gateway.refund(payment.id(), "refund-" + payment.id());
        String again = gateway.refund(payment.id(), "refund-" + payment.id());

        assertThat(again).isEqualTo(first).startsWith("re_");
        assertThat(gateway.refundCount() - refundsBefore).isEqualTo(1);
    }

    @Test
    void everyCopyOfTheServiceSeesTheSamePayments() {
        // A second copy starting up next to a running one, as when the order service scales out.
        FakePaymentGateway otherCopy = new FakePaymentGateway(jdbc);
        otherCopy.createTables();

        PaymentIntent payment = gateway.createPayment(request(5_000, uniqueKey()));
        otherCopy.buyerPaid(payment.id());

        assertThat(gateway.paymentStatus(payment.id())).isEqualTo(PaymentStatus.SUCCEEDED);
    }

    private static PaymentRequest request(long amountCents, String idempotencyKey) {
        return new PaymentRequest(UUID.randomUUID(), amountCents, "USD", idempotencyKey);
    }

    private static String uniqueKey() {
        return "order-" + UUID.randomUUID();
    }
}
