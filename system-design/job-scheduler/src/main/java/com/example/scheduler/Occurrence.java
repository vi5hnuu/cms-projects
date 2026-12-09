package com.example.scheduler;

import java.time.Instant;

/** One occurrence of a schedule. The run ID is built from the occurrence, never from the attempt, so a re-fire repeats it. */
public record Occurrence(String runId, Instant scheduledFor) {
    public static Occurrence of(long scheduleId, Instant scheduledFor) {
        return new Occurrence(scheduleId + "@" + scheduledFor, scheduledFor);   // 119738991108444167@2027-03-01T01:30:00Z
    }
}
