package com.example.notify;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Does a customer allow this category on this channel? Read by the planner and again by the worker just
 * before sending, so an opt-out wins even for deliveries already planned (article 293, deep dive 3).
 */
@Component
public class Settings {
    private final JdbcClient db;

    Settings(JdbcClient db) {
        this.db = db;
    }

    public boolean allowed(String userId, String category, String channel) {
        return db.sql("""
                SELECT NOT d.mutable OR coalesce(p.enabled, d.default_on)
                FROM channel_defaults d
                LEFT JOIN preferences p ON (p.user_id, p.category, p.channel) = (?, d.category, d.channel)
                WHERE d.category = ? AND d.channel = ?""")
                .params(userId, category, channel).query(Boolean.class).optional().orElse(false);
    }

    /** The worker's re-check. Production reads a cache (event + 30 s expiry); this reads the table. */
    public boolean stillAllowed(Delivery d) {
        return allowed(d.userId(), d.category(), d.channel());
    }
}
