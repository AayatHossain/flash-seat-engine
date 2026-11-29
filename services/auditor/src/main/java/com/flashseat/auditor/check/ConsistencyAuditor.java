package com.flashseat.auditor.check;

import com.flashseat.auditor.check.Violation.Type;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.InstantSource;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/** Runs the audit, remembers the latest report and publishes it as metrics, so a violation can page someone. */
public class ConsistencyAuditor {

    private static final Logger log = LoggerFactory.getLogger(ConsistencyAuditor.class);

    private final SnapshotReader reader;
    private final ViolationTracker tracker;
    private final InstantSource clock;
    private final MeterRegistry metrics;
    private final AtomicReference<AuditReport> latest = new AtomicReference<>();

    public ConsistencyAuditor(SnapshotReader reader, ViolationTracker tracker, InstantSource clock, MeterRegistry metrics) {
        this.reader = reader;
        this.tracker = tracker;
        this.clock = clock;
        this.metrics = metrics;
        for (Type type : Type.values()) {
            Gauge.builder("flashseat.audit.violations", () -> count(type))
                    .description("Confirmed consistency violations in the latest audit")
                    .tag("type", type.name().toLowerCase())
                    .register(metrics);
        }
        Gauge.builder("flashseat.audit.pending", () -> latestOr(0, AuditReport::pendingMismatches))
                .description("Mismatches still inside the grace period (normally just lag)")
                .register(metrics);
        Gauge.builder("flashseat.audit.sold.seats", () -> latestOr(0, AuditReport::soldSeats)).register(metrics);
        Gauge.builder("flashseat.audit.last.success", () -> latestOr(0, report -> report.finishedAt().getEpochSecond()))
                .description("When the last audit finished")
                .baseUnit("seconds")
                .register(metrics);
    }

    public synchronized AuditReport run() {
        try {
            Snapshot snapshot = reader.read();
            ViolationTracker.Result result = tracker.update(ConsistencyRules.check(snapshot));
            AuditReport report = new AuditReport(clock.instant(), snapshot.soldSeats().size(),
                    snapshot.paidSeats().size(), snapshot.tickets().size(), result.confirmed(), result.pending());
            latest.set(report);
            metrics.counter("flashseat.audit.runs", "outcome", "ok").increment();
            report.violations().forEach(violation -> log.error("Consistency violation: {}", violation));
            return report;
        } catch (RuntimeException e) {
            metrics.counter("flashseat.audit.runs", "outcome", "failed").increment();
            throw e;
        }
    }

    public Optional<AuditReport> latest() {
        return Optional.ofNullable(latest.get());
    }

    private long count(Type type) {
        return latestOr(0L, report -> report.violations().stream().filter(v -> v.type() == type).count());
    }

    private <T extends Number> T latestOr(T fallback, Function<AuditReport, T> value) {
        AuditReport report = latest.get();
        return report == null ? fallback : value.apply(report);
    }
}
