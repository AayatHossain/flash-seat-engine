package com.flashseat.auditor.check;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "flashseat.audit.scheduled", havingValue = "true", matchIfMissing = true)
public class AuditSchedule {

    private static final Logger log = LoggerFactory.getLogger(AuditSchedule.class);

    private final ConsistencyAuditor auditor;

    public AuditSchedule(ConsistencyAuditor auditor) {
        this.auditor = auditor;
    }

    @Scheduled(fixedDelayString = "${flashseat.audit.interval}", initialDelayString = "${flashseat.audit.interval}")
    public void run() {
        try {
            AuditReport report = auditor.run();
            log.debug("Audit: {} sold seats, {} violations, {} pending", report.soldSeats(),
                    report.violations().size(), report.pendingMismatches());
        } catch (RuntimeException e) {
            // A database being unreachable is not a consistency problem; the next run tries again.
            log.warn("Audit failed, will retry: {}", e.getMessage());
        }
    }
}
