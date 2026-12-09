package com.example.scheduler;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The schedule store: schedules with a next_fire_at index per shard. */
@Repository
public class Schedules {
    public static final int SHARDS = 8;

    private final JdbcClient db;

    public Schedules(JdbcClient db) {
        this.db = db;
    }

    public long create(String cron, ZoneId zone, String targetUrl, String queue, String payloadJson,
                       MissedPolicy.Missed missed, Instant firstFire) {
        long id = db.sql("SELECT nextval('schedule_ids')").query(Long.class).single();
        db.sql("""
                INSERT INTO schedules (id, shard, cron, time_zone, target_url, queue, payload, missed, next_fire_at)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?)""")
            .params(id, (int) (id % SHARDS), cron, zone.getId(), targetUrl, queue, payloadJson,
                    missed.name().toLowerCase(Locale.ROOT), Timestamp.from(firstFire))
            .update();
        return id;
    }

    /** Due schedules of one shard, due by the database's clock, locked so a concurrent fire step skips them. */
    public List<DueSchedule> lockDue(int shard, int limit) {
        return db.sql("""
                SELECT id, cron, time_zone, next_fire_at, missed, now() AS db_now
                FROM schedules
                WHERE shard = ? AND state = 'active' AND next_fire_at <= now()
                ORDER BY next_fire_at
                LIMIT ?
                FOR UPDATE SKIP LOCKED""")
            .params(shard, limit)
            .query(Schedules::due)
            .list();
    }

    /** Move a schedule to its next occurrence, or finish it when none is left. */
    public void advance(long id, Instant nextFireAt) {
        db.sql("""
                UPDATE schedules
                SET next_fire_at = ?, state = CASE WHEN ?::timestamptz IS NULL THEN 'done' ELSE 'active' END
                WHERE id = ?""")
            .params(ts(nextFireAt), ts(nextFireAt), id)
            .update();
    }

    private static DueSchedule due(ResultSet rs, int row) throws SQLException {
        return new DueSchedule(rs.getLong("id"), rs.getString("cron"), ZoneId.of(rs.getString("time_zone")),
                rs.getTimestamp("next_fire_at").toInstant(),
                MissedPolicy.Missed.valueOf(rs.getString("missed").toUpperCase(Locale.ROOT)),
                rs.getTimestamp("db_now").toInstant());
    }

    static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
