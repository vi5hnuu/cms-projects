package com.example.shortener.clicks;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The stats store: per-minute counts plus the Kafka offsets they include (article 288). */
@Repository
public class StatsRepository {
    /** A late event may still arrive this long after its minute; earlier minutes are final. */
    static final String ALLOWED_LATENESS = "5 minutes";

    private final JdbcTemplate jdbc;
    private final JdbcClient db;

    public StatsRepository(JdbcTemplate jdbc, JdbcClient db) {
        this.jdbc = jdbc;
        this.db = db;
    }

    public record MinuteCount(String code, Instant minute, String country, boolean bot, long clicks) {}

    /** Highest offset of this partition already in the counts, or -1. */
    public long appliedOffset(int partition) {
        return db.sql("SELECT last_offset FROM applied_offsets WHERE kafka_partition = :p")
                .param("p", partition).query(Long.class).optional().orElse(-1L);
    }

    /**
     * Adds the counts and records the offset in ONE statement, so both commit or neither does.
     * The WHERE on the offset makes a replay of an already-applied batch a no-op: the claim
     * returns no row and no count is added (article 288's SQL, with arrays for the batch).
     */
    public boolean flush(int partition, long lastOffset, Instant maxEventTime, List<MinuteCount> rows) {
        String sql = """
                WITH claim AS (
                  INSERT INTO applied_offsets VALUES (?, ?, ?)
                  ON CONFLICT (kafka_partition) DO UPDATE
                    SET last_offset = EXCLUDED.last_offset,
                        max_event_time = GREATEST(applied_offsets.max_event_time, EXCLUDED.max_event_time)
                  WHERE applied_offsets.last_offset < EXCLUDED.last_offset
                  RETURNING 1
                ), applied AS (
                  INSERT INTO clicks_by_minute (code, minute, country, bot, clicks)
                  SELECT * FROM unnest(?::text[], ?::timestamptz[], ?::text[], ?::boolean[], ?::bigint[])
                  WHERE EXISTS (SELECT 1 FROM claim)
                  ON CONFLICT (code, minute, country, bot) DO UPDATE SET clicks = clicks_by_minute.clicks + EXCLUDED.clicks
                )
                SELECT count(*) FROM claim""";
        Integer claimed = jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement(sql);
            ps.setInt(1, partition);
            ps.setLong(2, lastOffset);
            ps.setTimestamp(3, Timestamp.from(maxEventTime));
            ps.setArray(4, con.createArrayOf("text", rows.stream().map(MinuteCount::code).toArray()));
            ps.setArray(5, con.createArrayOf("timestamptz", rows.stream().map(r -> Timestamp.from(r.minute())).toArray()));
            ps.setArray(6, con.createArrayOf("text", rows.stream().map(MinuteCount::country).toArray()));
            ps.setArray(7, con.createArrayOf("boolean", rows.stream().map(MinuteCount::bot).toArray()));
            ps.setArray(8, con.createArrayOf("bigint", rows.stream().map(MinuteCount::clicks).toArray()));
            return ps;
        }, (ResultSet rs) -> rs.next() ? rs.getInt(1) : 0);
        return claimed != null && claimed > 0;
    }

    /** The watermark: minutes before it are complete. The slowest partition holds it back. */
    public Instant completeUntil() {
        return db.sql("SELECT min(max_event_time) - CAST(:late AS interval) FROM applied_offsets")
                .param("late", ALLOWED_LATENESS)
                .query((rs, n) -> {
                    Timestamp t = rs.getTimestamp(1);
                    return t == null ? null : t.toInstant();
                }).single();
    }

    public record Bucket(Instant start, String country, long clicks, long botFetches) {}

    public List<Bucket> buckets(String code, Instant from, Instant to, String interval, boolean byCountry) {
        String country = byCountry ? "country" : "NULL::text";
        return db.sql("""
                SELECT date_trunc(:interval, minute, 'UTC') AS start, %s AS country,
                       sum(clicks) FILTER (WHERE NOT bot) AS humans,
                       sum(clicks) FILTER (WHERE bot)     AS bots
                FROM clicks_by_minute
                WHERE code = :code AND minute >= :from AND minute < :to
                GROUP BY 1, 2 ORDER BY 1, 2""".formatted(country))
                .param("interval", interval)
                .param("code", code)
                .param("from", Timestamp.from(from))
                .param("to", Timestamp.from(to))
                .query((rs, n) -> new Bucket(rs.getTimestamp("start").toInstant(), rs.getString("country"),
                        rs.getLong("humans"), rs.getLong("bots")))
                .list();
    }
}
