package com.flashseat.order.payment;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Behaves like Stripe for the parts checkout relies on: payment ids look like {@code pi_...}, an
 * idempotency key always returns the payment it first created, and a payment succeeds only once the
 * buyer has paid. Payments are kept in the order database, so every copy of the order service sees the
 * same ones, just as they would all talk to the same Stripe account.
 */
public class FakePaymentGateway implements PaymentGateway {

    private final JdbcClient jdbc;

    public FakePaymentGateway(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The fake's tables belong to the fake, not to the order service's schema, so Flyway does not own them.
     * Several copies may start at once; the lock lets one create the tables while the others wait.
     */
    public void createTables() {
        jdbc.sql("""
                DO $$
                BEGIN
                    PERFORM pg_advisory_xact_lock(hashtext('fake_payment_provider'));
                    CREATE TABLE IF NOT EXISTS fake_payments (
                        id              text PRIMARY KEY,
                        idempotency_key text NOT NULL UNIQUE,
                        client_secret   text NOT NULL,
                        amount_cents    bigint NOT NULL,
                        currency        text NOT NULL,
                        status          text NOT NULL,
                        created_at      timestamptz NOT NULL DEFAULT now()
                    );
                    CREATE TABLE IF NOT EXISTS fake_refunds (
                        idempotency_key text PRIMARY KEY,
                        refund_id       text NOT NULL
                    );
                END
                $$
                """).update();
    }

    @Override
    public PaymentIntent createPayment(PaymentRequest request) {
        String id = "pi_fake_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.sql("""
                        INSERT INTO fake_payments (id, idempotency_key, client_secret, amount_cents, currency, status)
                        VALUES (:id, :key, :secret, :amount, :currency, 'WAITING')
                        ON CONFLICT (idempotency_key) DO NOTHING
                        """)
                .param("id", id)
                .param("key", request.idempotencyKey())
                .param("secret", id + "_secret_" + randomHex())
                .param("amount", request.amountCents())
                .param("currency", request.currency())
                .update();

        PaymentIntent payment = jdbc.sql("""
                        SELECT id, client_secret, amount_cents, currency FROM fake_payments WHERE idempotency_key = :key
                        """)
                .param("key", request.idempotencyKey())
                .query((rs, row) -> new PaymentIntent(rs.getString("id"), rs.getString("client_secret"),
                        rs.getLong("amount_cents"), rs.getString("currency")))
                .single();

        // Stripe refuses to reuse a key for different parameters, and so do we.
        if (payment.amountCents() != request.amountCents() || !payment.currency().equals(request.currency())) {
            throw new PaymentGatewayException("Idempotency key " + request.idempotencyKey() + " was used with different parameters", null);
        }
        return payment;
    }

    @Override
    public String refund(String paymentIntentId, String idempotencyKey) {
        jdbc.sql("INSERT INTO fake_refunds (idempotency_key, refund_id) VALUES (:key, :refundId) ON CONFLICT DO NOTHING")
                .param("key", idempotencyKey)
                .param("refundId", "re_fake_" + UUID.randomUUID().toString().replace("-", ""))
                .update();
        return jdbc.sql("SELECT refund_id FROM fake_refunds WHERE idempotency_key = :key")
                .param("key", idempotencyKey)
                .query(String.class)
                .single();
    }

    @Override
    public PaymentStatus paymentStatus(String paymentIntentId) {
        Optional<String> status = jdbc.sql("SELECT status FROM fake_payments WHERE id = :id")
                .param("id", paymentIntentId)
                .query(String.class)
                .optional();
        return PaymentStatus.valueOf(status.orElseThrow(
                () -> new PaymentGatewayException("No such payment: " + paymentIntentId, null)));
    }

    /**
     * What the buyer's browser does with the real provider: completes the payment.
     * Returns false for a payment the provider does not know.
     */
    public boolean buyerPaid(String paymentIntentId) {
        return jdbc.sql("UPDATE fake_payments SET status = 'SUCCEEDED' WHERE id = :id")
                .param("id", paymentIntentId)
                .update() == 1;
    }

    public int paymentCount() {
        return jdbc.sql("SELECT count(*) FROM fake_payments").query(Integer.class).single();
    }

    public int refundCount() {
        return jdbc.sql("SELECT count(*) FROM fake_refunds").query(Integer.class).single();
    }

    private static String randomHex() {
        byte[] secret = new byte[16];
        ThreadLocalRandom.current().nextBytes(secret);
        return HexFormat.of().formatHex(secret);
    }
}
