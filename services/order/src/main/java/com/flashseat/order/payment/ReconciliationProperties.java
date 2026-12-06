package com.flashseat.order.payment;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "flashseat.payments.reconciliation")
public record ReconciliationProperties(boolean enabled, Duration interval, Duration stuckAfter, Duration giveUpAfter,
                                       int batchSize) {
}
