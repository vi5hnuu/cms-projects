package com.example.crawler.crawl;

import com.example.crawler.host.HostState;
import com.example.crawler.robots.RobotsRules;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The hosts table: the durable copy of every {@link HostState}, so politeness and robots survive a restart. */
public class HostRepository {
    private final JdbcClient db;

    public HostRepository(JdbcClient db) {
        this.db = db;
    }

    public void save(HostState h) {
        db.sql("""
                INSERT INTO hosts (host, delay_ms, next_fetch_at, robots_status, robots_body, robots_fetched_at,
                                   robots_expires_at, error_streak, blocked, max_rate_per_s, url_count)
                VALUES (:host, :delay, :next, :rs, :rb, :rf, :re, :streak, :blocked, :rate, :count)
                ON CONFLICT (host) DO UPDATE SET delay_ms = EXCLUDED.delay_ms, next_fetch_at = EXCLUDED.next_fetch_at,
                  robots_status = EXCLUDED.robots_status, robots_body = EXCLUDED.robots_body,
                  robots_fetched_at = EXCLUDED.robots_fetched_at, robots_expires_at = EXCLUDED.robots_expires_at,
                  error_streak = EXCLUDED.error_streak, blocked = EXCLUDED.blocked,
                  max_rate_per_s = EXCLUDED.max_rate_per_s, url_count = EXCLUDED.url_count
                """)
            .param("host", h.host())
            .param("delay", h.delay().toMillis())
            .param("next", ts(h.nextFetchAt()))
            .param("rs", h.robotsStatus())
            .param("rb", h.robotsBody())
            .param("rf", ts(h.robotsFetchedAt()))
            .param("re", ts(h.robotsExpiresAt()))
            .param("streak", h.errorStreak())
            .param("blocked", h.blocked())
            .param("rate", h.maxRatePerS())
            .param("count", h.urlCount())
            .update();
    }

    public List<HostState> loadAll() {
        return db.sql("SELECT * FROM hosts").query((rs, i) -> {
            HostState h = new HostState(rs.getString("host"), Duration.ofMillis(rs.getLong("delay_ms")),
                rs.getTimestamp("next_fetch_at").toInstant());
            Integer status = (Integer) rs.getObject("robots_status");
            if (status != null) {
                String body = rs.getString("robots_body");
                RobotsRules rules = status / 100 == 2 ? RobotsRules.parse(body == null ? "" : body) : RobotsRules.fromResponse(status, "");
                h.robots(rules, status, body, instant(rs.getTimestamp("robots_fetched_at")), instant(rs.getTimestamp("robots_expires_at")));
            }
            h.errorStreak(rs.getInt("error_streak"));
            h.blocked(rs.getBoolean("blocked"));
            h.maxRatePerS((Double) rs.getObject("max_rate_per_s"));
            h.urlCount(rs.getInt("url_count"));
            return h;
        }).list();
    }

    static Timestamp ts(Instant t) {
        return t == null ? null : Timestamp.from(t);
    }

    static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
