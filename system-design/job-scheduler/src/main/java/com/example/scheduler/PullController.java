package com.example.scheduler;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The pull API (article 360, deep dive 2): workers lease runs from a queue, send heartbeats, and complete or fail
 * them with their lease token. A stale token gets 409 Conflict.
 */
@RestController
public class PullController {
    static final int DEFAULT_LEASE_SECONDS = 60;

    public record LeaseRequest(String worker, Integer maxRuns, Integer leaseSeconds) {}
    public record TokenRequest(long leaseToken, Integer leaseSeconds, String error) {}
    public record Leased(String runId, Instant scheduledFor, int attempt, long leaseToken, Instant leaseExpiresAt,
                         @JsonRawValue String payload) {}

    private final Runs runs;

    public PullController(Runs runs) {
        this.runs = runs;
    }

    @PostMapping("/v1/queues/{queue}/runs:lease")
    public List<Leased> lease(@PathVariable String queue, @RequestBody LeaseRequest req) {
        String worker = req.worker() == null ? "anonymous" : req.worker();
        int max = req.maxRuns() == null ? 1 : req.maxRuns();
        return runs.claimFromQueue(queue, worker, max, leaseSeconds(req.leaseSeconds())).stream()
            .map(r -> new Leased(r.runId(), r.scheduledFor(), r.attempt(), r.leaseToken(), r.leaseExpiresAt(), r.payload()))
            .toList();
    }

    @PostMapping("/v1/runs/{runId}:heartbeat")
    public ResponseEntity<?> heartbeat(@PathVariable String runId, @RequestBody TokenRequest req) {
        return runs.heartbeat(runId, req.leaseToken(), leaseSeconds(req.leaseSeconds()))
            .<ResponseEntity<?>>map(until -> ResponseEntity.ok(Map.of("lease_expires_at", until)))
            .orElseGet(PullController::stale);
    }

    @PostMapping("/v1/runs/{runId}:complete")
    public ResponseEntity<?> complete(@PathVariable String runId, @RequestBody TokenRequest req) {
        return runs.complete(runId, req.leaseToken()) ? ResponseEntity.ok(Map.of("state", "succeeded")) : stale();
    }

    @PostMapping("/v1/runs/{runId}:fail")
    public ResponseEntity<?> fail(@PathVariable String runId, @RequestBody TokenRequest req) {
        return runs.fail(runId, req.leaseToken(), req.error() == null ? "failed by worker" : req.error(), true)
            .<ResponseEntity<?>>map(state -> ResponseEntity.ok(Map.of("state", state)))
            .orElseGet(PullController::stale);
    }

    private static ResponseEntity<?> stale() {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "stale lease token: stop working on this run"));
    }

    private static int leaseSeconds(Integer requested) {
        return requested == null ? DEFAULT_LEASE_SECONDS : Math.clamp(requested, 1, 3600);
    }
}
