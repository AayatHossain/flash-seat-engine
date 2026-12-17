package com.flashseat.order.api;

import com.flashseat.order.payment.FakePaymentGateway;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Stands in for the provider's payment page, only while the fake provider is in use. With Stripe the
 * buyer's browser pays Stripe directly and Stripe then sends us a webhook; load tests do the same here.
 * The provider knowing the payment succeeded is what lets the reconciler finish an order whose webhook was lost.
 */
@RestController
@ConditionalOnProperty(name = "flashseat.payments.provider", havingValue = "fake", matchIfMissing = true)
public class FakePaymentProviderController {

    private final FakePaymentGateway provider;

    public FakePaymentProviderController(FakePaymentGateway provider) {
        this.provider = provider;
    }

    @PostMapping("/payments/fake-provider/{paymentIntentId}/pay")
    public ResponseEntity<Void> buyerPays(@PathVariable String paymentIntentId) {
        return provider.buyerPaid(paymentIntentId) ? ResponseEntity.ok().build() : ResponseEntity.notFound().build();
    }
}
