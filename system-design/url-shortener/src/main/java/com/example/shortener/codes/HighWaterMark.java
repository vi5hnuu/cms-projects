package com.example.shortener.codes;

import java.time.Clock;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * One more than the highest ID any server has claimed (article 287). A generated code that
 * decodes to an ID at or above it was never issued, so the redirect answers 404 without a lookup.
 * The value is cached and re-read when a code is above it, at most once a second, so a scanner's
 * random codes cost at most one small query a second while new blocks from other servers become
 * visible within a second.
 */
@Component
public class HighWaterMark {
    private static final long REFRESH_MS = 1_000;

    private final JdbcClient db;
    private final Clock clock;
    private volatile long value;
    private volatile long readAt;   // epoch millis of the last read; 0 = never read

    public HighWaterMark(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    /** True if some server has claimed this ID (the link may still not exist: a crashed block). */
    public boolean mayHaveIssued(long id) {
        if (id < value) return true;
        long now = clock.millis();
        if (now - readAt >= REFRESH_MS) {
            readAt = now;
            atLeast(db.sql("SELECT next_id FROM id_blocks WHERE name = 'links'").query(Long.class).single());
        }
        return id < value;
    }

    synchronized void atLeast(long v) {
        if (v > value) value = v;
    }
}
