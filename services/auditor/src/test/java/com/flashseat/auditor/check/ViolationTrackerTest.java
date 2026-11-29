package com.flashseat.auditor.check;

import com.flashseat.auditor.check.Violation.Type;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ViolationTrackerTest {

    private final MovableClock clock = new MovableClock();
    private final ViolationTracker tracker = new ViolationTracker(Duration.ofSeconds(60), clock);
    private final Violation missingTicket = new Violation(Type.PAID_WITHOUT_TICKET, UUID.randomUUID(), "A-1", "order x");

    @Test
    void aMismatchIsOnlyReportedOnceItOutlastsTheGracePeriod() {
        assertThat(tracker.update(List.of(missingTicket))).isEqualTo(new ViolationTracker.Result(List.of(), 1));

        clock.advance(Duration.ofSeconds(59));
        assertThat(tracker.update(List.of(missingTicket)).confirmed()).isEmpty();

        clock.advance(Duration.ofSeconds(1));
        assertThat(tracker.update(List.of(missingTicket)).confirmed()).containsExactly(missingTicket);
    }

    @Test
    void aMismatchThatClearsUpWasJustLag() {
        tracker.update(List.of(missingTicket));
        clock.advance(Duration.ofSeconds(30));
        assertThat(tracker.update(List.of())).isEqualTo(new ViolationTracker.Result(List.of(), 0));

        // If it comes back later, its grace period starts again.
        clock.advance(Duration.ofSeconds(40));
        assertThat(tracker.update(List.of(missingTicket)).pending()).isEqualTo(1);
    }

    private static final class MovableClock implements InstantSource {
        private Instant now = Instant.parse("2026-12-01T10:00:00Z");

        @Override
        public Instant instant() {
            return now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }
    }
}
