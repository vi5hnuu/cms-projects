package com.example.scheduler;

import java.time.Instant;

/** A run handed to a dispatcher or a pull worker, with the lease token it must show to finish it. */
public record ClaimedRun(String runId, Instant scheduledFor, int attempt, long leaseToken, Instant leaseExpiresAt,
                         String targetUrl, String payload) {
}
