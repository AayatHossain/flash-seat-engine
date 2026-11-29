package com.flashseat.auditor.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("flashseat.audit")
public record AuditProperties(Duration interval,
                              Duration gracePeriod,
                              Database inventory,
                              Database orders,
                              Database tickets) {

    public record Database(String url, String username, String password) {
    }
}
