package com.example.notify;

import java.time.Clock;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Writes customers' choices: from the app, or from the provider when someone replies STOP. */
@Component
public class Preferences {
    private final JdbcClient db;
    private final Clock clock;

    Preferences(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    public void set(String userId, String category, String channel, boolean enabled, String source) {
        db.sql("""
                INSERT INTO preferences (user_id, category, channel, enabled, source, changed_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, category, channel)
                DO UPDATE SET enabled = excluded.enabled, source = excluded.source, changed_at = excluded.changed_at""")
                .params(userId, category, channel, enabled, source, Notifications.ts(clock.instant())).update();
    }

    /** The provider blocks this number now; record it so the planner stops choosing it. */
    public void recordProviderOptOut(Delivery d) {
        set(d.userId(), d.category(), d.channel(), false, "provider");
    }
}
