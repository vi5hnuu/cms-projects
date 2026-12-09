package com.example.video;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * A durable DAG of jobs in PostgreSQL: a small stand-in for a workflow engine (article 306). Workers claim
 * a job whose dependencies are all done with FOR UPDATE SKIP LOCKED and hold it under a lease; a worker
 * that dies loses the lease and another one takes the job over. Every write is idempotent or fenced by the
 * attempt number, so retrying anything is safe.
 */
@Component
public class JobQueue {
    public static final Duration LEASE = Duration.ofSeconds(60);
    public static final int MAX_ATTEMPTS = 3;

    private final JdbcClient db;
    private final Clock clock;

    JobQueue(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    /** Starts the workflow for a video: its first job. A second start finds the row and does nothing. */
    public void start(String videoId) {
        enqueue(videoId, List.of(new Pipeline.Step("probe", 1, List.of())));
    }

    /** Inserts steps and their edges. Call inside the transaction that decides them. */
    void enqueue(String videoId, List<Pipeline.Step> steps) {
        for (Pipeline.Step s : steps)
            db.sql("""
                    INSERT INTO jobs (video_id, name, priority, state, run_after) VALUES (?, ?, ?, 'pending', ?)
                    ON CONFLICT (video_id, name) DO NOTHING""")
                    .params(videoId, s.name(), s.priority(), now()).update();
        for (Pipeline.Step s : steps)
            for (String dep : s.dependsOn())
                db.sql("""
                        INSERT INTO job_deps (job_id, depends_on)
                        SELECT j.id, d.id FROM jobs j, jobs d
                        WHERE j.video_id = :v AND j.name = :job AND d.video_id = :v AND d.name = :dep
                        ON CONFLICT DO NOTHING""")
                        .param("v", videoId).param("job", s.name()).param("dep", dep).update();
    }

    /**
     * Claims the most urgent runnable job: pending and due, or running with an expired lease, and with
     * every dependency done. Lower priority numbers (version 1 work) go first.
     */
    public Optional<Job> claim() {
        return db.sql("""
                UPDATE jobs SET state = 'running', attempts = attempts + 1, locked_until = :lease
                WHERE id = (
                    SELECT j.id FROM jobs j
                    WHERE ((j.state = 'pending' AND j.run_after <= :now) OR (j.state = 'running' AND j.locked_until < :now))
                      AND NOT EXISTS (SELECT 1 FROM job_deps d JOIN jobs p ON p.id = d.depends_on
                                      WHERE d.job_id = j.id AND p.state <> 'done')
                    ORDER BY j.priority, j.id
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED)
                RETURNING id, video_id, name, attempts AS attempt""")
                .param("now", now()).param("lease", now().plus(LEASE))
                .query(Job.class).optional();
    }

    /**
     * Marks the job done, stores its output and enqueues the steps it decided on, in one transaction.
     * Returns false, changing nothing, if this attempt lost its lease to another worker.
     */
    @Transactional
    public boolean complete(Job job, String output, List<Pipeline.Step> next) {
        int updated = db.sql("""
                UPDATE jobs SET state = 'done', output = ?, locked_until = NULL
                WHERE id = ? AND state = 'running' AND attempts = ?""")
                .params(output, job.id(), job.attempt()).update();
        if (updated == 0) return false;
        enqueue(job.videoId(), next);
        return true;
    }

    /**
     * A failed attempt: retried after a backoff (5 s, 10 s), or, when permanent or out of attempts, the job
     * fails and so does a video that isn't playable yet. A video that already plays version 1 stays ready.
     */
    @Transactional
    public boolean fail(Job job, String error, boolean permanent) {
        if (!permanent && job.attempt() < MAX_ATTEMPTS) {
            Duration backoff = Duration.ofSeconds(5L << (job.attempt() - 1));
            return db.sql("""
                    UPDATE jobs SET state = 'pending', run_after = ?, locked_until = NULL, last_error = ?
                    WHERE id = ? AND state = 'running' AND attempts = ?""")
                    .params(now().plus(backoff), error, job.id(), job.attempt()).update() == 1;
        }
        int updated = db.sql("""
                UPDATE jobs SET state = 'failed', locked_until = NULL, last_error = ?
                WHERE id = ? AND state = 'running' AND attempts = ?""")
                .params(error, job.id(), job.attempt()).update();
        if (updated == 0) return false;
        db.sql("UPDATE jobs SET state = 'failed', last_error = 'cancelled' WHERE video_id = ? AND state = 'pending'")
                .param(job.videoId()).update();
        db.sql("UPDATE videos SET status = 'failed', failure_reason = ? WHERE id = ? AND status = 'processing'")
                .params(job.name() + ": " + error, job.videoId()).update();
        return true;
    }

    /** Outputs of finished jobs of a video whose names start with the prefix, by name. */
    public Map<String, String> outputs(String videoId, String namePrefix) {
        return db.sql("SELECT name, output FROM jobs WHERE video_id = ? AND name LIKE ? AND state = 'done' ORDER BY name")
                .params(videoId, namePrefix + "%")
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2))).list().stream()
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (a, b) -> a, java.util.TreeMap::new));
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }
}
