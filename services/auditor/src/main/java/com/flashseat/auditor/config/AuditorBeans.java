package com.flashseat.auditor.config;

import com.flashseat.auditor.check.ConsistencyAuditor;
import com.flashseat.auditor.check.SnapshotReader;
import com.flashseat.auditor.check.ViolationTracker;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.InstantSource;

@Configuration
public class AuditorBeans {

    @Bean
    InstantSource clock() {
        return InstantSource.system();
    }

    @Bean
    HikariDataSource inventoryDatabase(AuditProperties properties, MeterRegistry metrics) {
        return readOnlyPool("inventory", properties.inventory(), metrics);
    }

    @Bean
    HikariDataSource ordersDatabase(AuditProperties properties, MeterRegistry metrics) {
        return readOnlyPool("orders", properties.orders(), metrics);
    }

    @Bean
    HikariDataSource ticketsDatabase(AuditProperties properties, MeterRegistry metrics) {
        return readOnlyPool("tickets", properties.tickets(), metrics);
    }

    @Bean
    SnapshotReader snapshotReader(@Qualifier("inventoryDatabase") HikariDataSource inventory,
                                  @Qualifier("ordersDatabase") HikariDataSource orders,
                                  @Qualifier("ticketsDatabase") HikariDataSource tickets) {
        return new SnapshotReader(JdbcClient.create(inventory), JdbcClient.create(orders), JdbcClient.create(tickets));
    }

    @Bean
    ConsistencyAuditor consistencyAuditor(SnapshotReader reader, AuditProperties properties,
                                          InstantSource clock, MeterRegistry metrics) {
        return new ConsistencyAuditor(reader, new ViolationTracker(properties.gracePeriod(), clock), clock, metrics);
    }

    private static HikariDataSource readOnlyPool(String name, AuditProperties.Database database, MeterRegistry metrics) {
        HikariDataSource pool = new HikariDataSource();
        pool.setPoolName(name);
        pool.setJdbcUrl(database.url());
        pool.setUsername(database.username());
        pool.setPassword(database.password());
        pool.setReadOnly(true);
        pool.setMaximumPoolSize(2);
        // Without a pool at startup the app still starts; the audit run just fails and is retried.
        pool.setInitializationFailTimeout(-1);
        pool.setMetricsTrackerFactory(new MicrometerMetricsTrackerFactory(metrics));
        return pool;
    }
}
