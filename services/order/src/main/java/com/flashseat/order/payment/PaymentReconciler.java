package com.flashseat.order.payment;

import com.flashseat.order.domain.Order;
import com.flashseat.order.domain.OrderService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Webhooks can be lost: the provider gives up, or every retry lands while we are overloaded. Then the seats
 * are sold but the order waits in PAYMENT_PENDING forever. This finds orders that have waited too long and
 * asks the provider directly. Running on several replicas at once is safe: every saga step is idempotent.
 */
@Component
public class PaymentReconciler {

    private static final Logger log = LoggerFactory.getLogger(PaymentReconciler.class);

    private final OrderService orders;
    private final CheckoutSaga saga;
    private final ReconciliationProperties properties;
    private final Counter finished;

    public PaymentReconciler(OrderService orders, CheckoutSaga saga, ReconciliationProperties properties, MeterRegistry meters) {
        this.orders = orders;
        this.saga = saga;
        this.properties = properties;
        this.finished = meters.counter("flashseat.payments.reconciled");
    }

    /** Returns how many paid orders it finished. */
    public int reconcileStuckPayments() {
        int done = 0;
        for (Order order : orders.findPaymentPending(properties.stuckAfter(), properties.giveUpAfter(), properties.batchSize())) {
            try {
                if (saga.reconcile(order)) {
                    done++;
                    finished.increment();
                    log.warn("Order {} was paid but its webhook never got through; finished it", order.id());
                }
            } catch (RuntimeException e) {
                // The provider or inventory is unreachable: nothing changed, the next run tries again.
                log.warn("Could not reconcile order {}, will retry: {}", order.id(), e.getMessage());
            }
        }
        return done;
    }
}
