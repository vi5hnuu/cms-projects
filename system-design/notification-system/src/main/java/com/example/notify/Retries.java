package com.example.notify;

import java.time.Clock;
import java.time.Duration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * A temporary failure waits in the database as 'retrying' with a not_before time; the scheduler puts it
 * back on its lane. (Article 294 also uses retry topics for short waits; this project keeps every wait here.)
 */
@Component
public class Retries {
    static final int MAX_ATTEMPTS = 6;
    private final JdbcClient db;
    private final Clock clock;

    Retries(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    public void schedule(Delivery d, Duration after) {
        if (d.attempts() >= MAX_ATTEMPTS) {
            db.sql("UPDATE deliveries SET state = 'failed', reason = 'attempts_exhausted' WHERE id = ? AND state = 'sending'")
                    .param(d.id()).update();
            return;
        }
        db.sql("UPDATE deliveries SET state = 'retrying', reason = ?, not_before = ? WHERE id = ? AND state = 'sending'")
                .params("retry_after_" + after.toSeconds() + "s", Notifications.ts(clock.instant().plus(after)), d.id())
                .update();
    }
}
