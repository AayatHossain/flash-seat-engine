package com.flashseat.inventory.scaling;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;

/**
 * Scaling on CPU reacts only after a flash sale has started, and a new pod needs time to start. But we
 * know when every sale opens, so the pods can be there before the crowd is. The autoscaler (KEDA) asks
 * this calendar how many pods it should run at least.
 */
@Component
public class SaleCalendar {

    private final JdbcClient jdbc;
    private final PreScaleProperties properties;
    private final InstantSource clock;

    public SaleCalendar(JdbcClient jdbc, PreScaleProperties properties, InstantSource clock) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.clock = clock;
    }

    public int podsWanted() {
        Instant now = clock.instant();
        boolean saleNearby = jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM events WHERE sale_opens_at BETWEEN :from AND :to)
                        """)
                .param("from", now.minus(properties.holdFor()).atOffset(ZoneOffset.UTC))
                .param("to", now.plus(properties.leadTime()).atOffset(ZoneOffset.UTC))
                .query(Boolean.class)
                .single();
        return saleNearby ? properties.pods() : 0;
    }
}
