package com.flashseat.order.payment;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "flashseat.payments.reconciliation.enabled", havingValue = "true")
public class PaymentReconciliationSchedule {

    private final PaymentReconciler reconciler;

    public PaymentReconciliationSchedule(PaymentReconciler reconciler) {
        this.reconciler = reconciler;
    }

    @Scheduled(fixedDelayString = "${flashseat.payments.reconciliation.interval}")
    public void run() {
        reconciler.reconcileStuckPayments();
    }
}
