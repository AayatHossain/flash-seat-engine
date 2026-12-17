package com.flashseat.order.api;

import com.flashseat.order.payment.FakePaymentGateway;
import com.flashseat.order.payment.PaymentGateway;
import com.flashseat.order.payment.PaymentGatewayException;
import com.flashseat.order.payment.PaymentIntent;
import com.flashseat.order.payment.PaymentRequest;
import com.flashseat.order.payment.PaymentStatus;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Test doubles for everything outside the order service: the inventory service and the payment provider. */
@TestConfiguration(proxyBeanMethods = false)
class CheckoutTestBeans {

    @Bean
    @Primary
    FakeInventoryClient fakeInventoryClient() {
        return new FakeInventoryClient();
    }

    @Bean
    @Primary
    SwitchablePaymentGateway switchablePaymentGateway(FakePaymentGateway fake) {
        return new SwitchablePaymentGateway(fake);
    }

    /** The fake gateway, plus a switch to simulate the provider being down. */
    static class SwitchablePaymentGateway implements PaymentGateway {

        private final FakePaymentGateway delegate;
        private volatile boolean down;

        SwitchablePaymentGateway(FakePaymentGateway delegate) {
            this.delegate = delegate;
        }

        @Override
        public PaymentIntent createPayment(PaymentRequest request) {
            failIfDown();
            return delegate.createPayment(request);
        }

        @Override
        public String refund(String paymentIntentId, String idempotencyKey) {
            failIfDown();
            return delegate.refund(paymentIntentId, idempotencyKey);
        }

        @Override
        public PaymentStatus paymentStatus(String paymentIntentId) {
            failIfDown();
            return delegate.paymentStatus(paymentIntentId);
        }

        void buyerPaid(String paymentIntentId) {
            delegate.buyerPaid(paymentIntentId);
        }

        void setDown(boolean down) {
            this.down = down;
        }

        int paymentCount() {
            return delegate.paymentCount();
        }

        int refundCount() {
            return delegate.refundCount();
        }

        private void failIfDown() {
            if (down) {
                throw new PaymentGatewayException("Simulated outage", null);
            }
        }
    }
}
