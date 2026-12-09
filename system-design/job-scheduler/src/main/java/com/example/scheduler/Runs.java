package com.example.scheduler;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs: one row per occurrence, and the ready queue. Webhook dispatchers and pull workers both take runs with a
 * lease; every lease raises the run's lease token, and only the current token can extend or finish the run.
 */
@Repository
public class Runs {
    private final JdbcClient db;
    private final RetryPolicy retryPolicy;

    public Runs(JdbcClient db, RetryPolicy retryPolicy) {
        this.db = db;
        this.retryPolicy = retryPolicy;
    }

    /** A repeated occurrence (same run ID) is dropped here. */
    public void insertReady(String runId, DueSchedule d, Instant scheduledFor) {
        db.sql("INSERT INTO runs (run_id, schedule_id, scheduled_for) VALUES (?, ?, ?) ON CONFLICT (run_id) DO NOTHING")
            .params(runId, d.id(), Timestamp.from(scheduledFor))
            .update();
    }

    public List<ClaimedRun> claimForWebhooks(String owner, int max, int leaseSeconds) {
        return claim("s.target_url IS NOT NULL", Map.of(), owner, max, leaseSeconds);
    }

    public List<ClaimedRun> claimFromQueue(String queue, String owner, int max, int leaseSeconds) {
        return claim("s.queue = :queue", Map.of("queue", queue), owner, max, leaseSeconds);
    }

    /**
     * Ready runs whose retry wait is over, plus running runs whose lease expired (the holder died or froze: that
     * attempt counts as failed). SKIP LOCKED keeps concurrent callers on different rows.
     */
    List<ClaimedRun> claim(String target, Map<String, ?> targetParams, String owner, int max, int leaseSeconds) {
        // An expired lease on the last attempt makes the run dead instead of handing it out again.
        db.sql("""
                UPDATE runs SET state = 'dead', last_error = 'lease expired', lease_owner = NULL
                WHERE state = 'running' AND lease_expires_at <= now() AND attempt >= :max""")
            .param("max", RetryPolicy.MAX_ATTEMPTS).update();
        return db.sql("""
                WITH pick AS (
                  SELECT r.run_id, s.target_url, s.payload::text AS payload
                  FROM runs r JOIN schedules s ON s.id = r.schedule_id
                  WHERE %s
                    AND ((r.state = 'ready' AND r.next_attempt_at <= now())
                      OR (r.state = 'running' AND r.lease_expires_at <= now()))
                  ORDER BY r.scheduled_for, r.run_id
                  LIMIT :n
                  FOR UPDATE OF r SKIP LOCKED)
                UPDATE runs r
                SET state = 'running', attempt = r.attempt + 1, lease_owner = :owner,
                    lease_token = r.lease_token + 1, lease_expires_at = now() + make_interval(secs => :lease)
                FROM pick
                WHERE r.run_id = pick.run_id
                RETURNING r.run_id, r.scheduled_for, r.attempt, r.lease_token, r.lease_expires_at,
                          pick.target_url, pick.payload""".formatted(target))
            .params(targetParams)
            .param("n", max).param("owner", owner).param("lease", leaseSeconds)
            .query(Runs::claimed)
            .list();
    }

    /** Extend the lease; empty when the token is stale. Being late is fine, being superseded is not. */
    public Optional<Instant> heartbeat(String runId, long token, int leaseSeconds) {
        return db.sql("""
                UPDATE runs SET lease_expires_at = now() + make_interval(secs => ?)
                WHERE run_id = ? AND lease_token = ? AND state = 'running'
                RETURNING lease_expires_at""")
            .params(leaseSeconds, runId, token)
            .query(Timestamp.class).optional().map(Timestamp::toInstant);
    }

    public boolean complete(String runId, long token) {
        return db.sql("""
                UPDATE runs SET state = 'succeeded', lease_owner = NULL, lease_expires_at = NULL, last_error = NULL
                WHERE run_id = ? AND lease_token = ? AND state = 'running'""")
            .params(runId, token)
            .update() == 1;
    }

    /**
     * A failed attempt: wait and retry (same run ID, next attempt), or dead when it can't be retried or attempts ran
     * out. Returns the new state, or empty when the token is stale.
     */
    @Transactional
    public Optional<String> fail(String runId, long token, String error, boolean retryable) {
        Optional<Integer> attempt = db.sql("SELECT attempt FROM runs WHERE run_id = ? AND lease_token = ? AND state = 'running' FOR UPDATE")
            .params(runId, token).query(Integer.class).optional();
        if (attempt.isEmpty()) {
            return Optional.empty();
        }
        String state = retryable && attempt.get() < RetryPolicy.MAX_ATTEMPTS ? "ready" : "dead";
        long waitMs = state.equals("ready") ? retryPolicy.backoff(attempt.get()).toMillis() : 0;
        db.sql("""
                UPDATE runs SET state = ?, next_attempt_at = now() + make_interval(secs => ? / 1000.0),
                       lease_owner = NULL, lease_expires_at = NULL, last_error = ?
                WHERE run_id = ?""")
            .params(state, waitMs, error, runId)
            .update();
        return Optional.of(state);
    }

    public record RunView(String runId, String state, int attempt, Instant scheduledFor, Instant nextAttemptAt,
                          long leaseToken, String lastError) {}

    public List<RunView> forSchedule(long scheduleId) {
        return db.sql("""
                SELECT run_id, state, attempt, scheduled_for, next_attempt_at, lease_token, last_error
                FROM runs WHERE schedule_id = ? ORDER BY scheduled_for, run_id""")
            .param(scheduleId)
            .query((rs, row) -> new RunView(rs.getString("run_id"), rs.getString("state"), rs.getInt("attempt"),
                    rs.getTimestamp("scheduled_for").toInstant(), rs.getTimestamp("next_attempt_at").toInstant(),
                    rs.getLong("lease_token"), rs.getString("last_error")))
            .list();
    }

    private static ClaimedRun claimed(ResultSet rs, int row) throws SQLException {
        return new ClaimedRun(rs.getString("run_id"), rs.getTimestamp("scheduled_for").toInstant(), rs.getInt("attempt"),
                rs.getLong("lease_token"), rs.getTimestamp("lease_expires_at").toInstant(),
                rs.getString("target_url"), rs.getString("payload"));
    }
}
