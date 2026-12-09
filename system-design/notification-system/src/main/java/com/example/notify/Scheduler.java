package com.example.notify;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The database as a timer (article 293, deep dive 4): releases deferred and retrying deliveries when due,
 * and republishes queued ones nobody claimed within a minute (a publish lost after the commit).
 */
@Component
public class Scheduler {
    private static final Logger log = LoggerFactory.getLogger(Scheduler.class);
    static final Duration REPUBLISH_AFTER = Duration.ofMinutes(1);
    private final JdbcClient db;
    private final LanePublisher lanes;
    private final TransactionTemplate tx;
    private final Clock clock;

    Scheduler(JdbcClient db, LanePublisher lanes, TransactionTemplate tx, Clock clock) {
        this.db = db;
        this.lanes = lanes;
        this.tx = tx;
        this.clock = clock;
    }

    record Due(long id, String lane) {}

    @Scheduled(fixedDelay = 500)
    void tick() {
        try {
            Instant now = clock.instant();
            List<Due> due = tx.execute(s -> db.sql("""
                    WITH due AS (
                      SELECT id FROM deliveries
                      WHERE state IN ('scheduled', 'retrying') AND not_before <= ?
                      ORDER BY not_before LIMIT 1000
                      FOR UPDATE SKIP LOCKED)              -- several scheduler instances never take the same rows
                    UPDATE deliveries d SET state = 'queued', queued_at = ?
                    FROM due WHERE d.id = due.id
                    RETURNING d.id, d.lane""")
                    .params(Notifications.ts(now), Notifications.ts(now)).query(Due.class).list());
            List<Due> stale = tx.execute(s -> db.sql("""
                    UPDATE deliveries SET queued_at = ?
                    WHERE id IN (SELECT id FROM deliveries WHERE state = 'queued' AND queued_at < ?
                                 ORDER BY queued_at LIMIT 1000 FOR UPDATE SKIP LOCKED)
                    RETURNING id, lane""")
                    .params(Notifications.ts(now), Notifications.ts(now.minus(REPUBLISH_AFTER)))
                    .query(Due.class).list());
            due.forEach(d -> lanes.publish(d.id(), d.lane()));
            stale.forEach(d -> lanes.publish(d.id(), d.lane()));   // duplicates are absorbed by the claim
        } catch (RuntimeException e) {
            log.warn("scheduler pass failed, the next one retries: {}", e.getMessage());
        }
    }
}
