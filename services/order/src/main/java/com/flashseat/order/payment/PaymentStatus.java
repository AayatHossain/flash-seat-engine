package com.flashseat.order.payment;

/** Where a payment stands at the provider. Stripe's other states (requires_action, processing, ...) all mean WAITING. */
public enum PaymentStatus {
    WAITING,
    SUCCEEDED
}
