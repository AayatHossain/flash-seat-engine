package com.flashseat.auditor.check;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;

/** The result of one audit run. */
public record AuditReport(Instant finishedAt,
                          int soldSeats,
                          int paidSeats,
                          int tickets,
                          List<Violation> violations,
                          int pendingMismatches) {

    @JsonProperty
    public boolean consistent() {
        return violations.isEmpty();
    }
}
