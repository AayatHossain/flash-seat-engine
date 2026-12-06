package com.flashseat.inventory.scaling;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * @param leadTime how long before a sale opens the extra pods are wanted (they need time to start)
 * @param holdFor  how long after it opened they are kept; afterwards CPU alone decides
 * @param pods     how many pods to run while a sale is in that window
 */
@ConfigurationProperties(prefix = "flashseat.pre-scale")
public record PreScaleProperties(Duration leadTime, Duration holdFor, int pods) {
}
