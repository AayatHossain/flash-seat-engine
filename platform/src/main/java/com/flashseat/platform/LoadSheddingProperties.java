package com.flashseat.platform;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * How many requests one replica works on at once before it turns new ones away.
 * About throughput × acceptable latency: a replica that serves 800 holds per second within the
 * 200 ms SLO has about 160 requests in flight, so 100 keeps it inside the SLO with room to spare.
 */
@ConfigurationProperties("flashseat.load-shedding")
public record LoadSheddingProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("100") int maxConcurrentRequests,
        @DefaultValue("1s") Duration retryAfter) {
}
