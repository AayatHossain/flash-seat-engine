package com.flashseat.auditor.check;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The services agree eventually, not instantly: a seat is sold a moment before its order is marked paid,
 * and a ticket arrives seconds later through Kafka. So a mismatch is only reported once it has lasted
 * longer than the grace period. Anything that clears up by itself before then was normal lag.
 */
public class ViolationTracker {

    private final Duration gracePeriod;
    private final InstantSource clock;
    private final Map<String, Instant> firstSeen = new HashMap<>();

    public ViolationTracker(Duration gracePeriod, InstantSource clock) {
        this.gracePeriod = gracePeriod;
        this.clock = clock;
    }

    public synchronized Result update(List<Violation> found) {
        Instant now = clock.instant();
        Set<String> stillThere = found.stream().map(Violation::key).collect(Collectors.toSet());
        firstSeen.keySet().retainAll(stillThere);

        List<Violation> confirmed = new ArrayList<>();
        int pending = 0;
        for (Violation violation : found) {
            Instant since = firstSeen.computeIfAbsent(violation.key(), key -> now);
            if (now.isBefore(since.plus(gracePeriod))) {
                pending++;
            } else {
                confirmed.add(violation);
            }
        }
        return new Result(confirmed, pending);
    }

    /** Confirmed violations, and how many mismatches are still inside the grace period. */
    public record Result(List<Violation> confirmed, int pending) {
    }
}
