package com.example.filesync;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Mark and sweep, per namespace: delete a block only if no kept revision uses it AND nobody touched it for the
 * grace period. No reference counts are kept, so nothing can drift; the live set is recomputed every run.
 */
@Component
public class BlockCollector {
    private final JdbcClient db;
    private final Clock clock;
    private final Duration grace;

    BlockCollector(JdbcClient db, Clock clock, @Value("${filesync.gc-grace}") Duration grace) {
        this.db = db;
        this.clock = clock;
        this.grace = grace;
    }

    /**
     * One statement, so the race with a commit is settled by row locks: if a commit has touched a candidate block,
     * this DELETE waits for that commit, re-checks the row's new last_seen and skips it.
     */
    public List<String> collect(long ns) {
        Instant now = clock.instant();
        return db.sql("""
                DELETE FROM blocks b
                WHERE b.ns_id = ? AND b.last_seen < ?
                  AND NOT EXISTS (SELECT 1 FROM revisions r
                                  WHERE r.ns_id = b.ns_id AND b.hash = ANY (r.block_list)
                                    AND (r.keep_until IS NULL OR r.keep_until > ?))
                RETURNING b.hash""")
                .params(ns, Blocks.at(now.minus(grace)), Blocks.at(now))
                .query(String.class).list();
    }

    @Scheduled(fixedDelayString = "${filesync.gc-every}")
    void collectAll() {
        for (long ns : db.sql("SELECT DISTINCT ns_id FROM blocks").query(Long.class).list()) collect(ns);
    }
}
