package com.example.notify;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The hard case (article 294, deep dive 6): a send that ended with no answer. Rows stuck in 'sending'
 * (the worker died) become 'unknown'; each 'unknown' row is reconciled per channel and category.
 */
@Component
public class Sweeper {
    private static final Logger log = LoggerFactory.getLogger(Sweeper.class);
    static final Duration STUCK_AFTER = Duration.ofMinutes(2);    // call timeout plus a margin
    static final Duration LOOK_AFTER = Duration.ofMinutes(1);     // looking earlier finds accepted messages missing
    /** A missing code or courier alert is worse than a duplicate; a duplicate offer is worse than none. */
    static final Set<String> RESEND_WHEN_IN_DOUBT = Set.of("security", "order_updates");

    private final JdbcClient db;
    private final Providers providers;
    private final LanePublisher lanes;
    private final Clock clock;

    Sweeper(JdbcClient db, Providers providers, LanePublisher lanes, Clock clock) {
        this.db = db;
        this.providers = providers;
        this.lanes = lanes;
        this.clock = clock;
    }

    record InDoubt(long id, String channel, String provider, String category, String lane) {}

    @Scheduled(fixedDelay = 1000)
    void sweep() {
        try {
            Instant now = clock.instant();
            db.sql("UPDATE deliveries SET state = 'unknown', reason = 'worker_lost' WHERE state = 'sending' AND claimed_at < ?")
                    .param(Notifications.ts(now.minus(STUCK_AFTER))).update();
            List<InDoubt> rows = db.sql("""
                    SELECT id, channel, provider, category, lane FROM deliveries
                    WHERE state = 'unknown' AND claimed_at < ? ORDER BY claimed_at LIMIT 100""")
                    .param(Notifications.ts(now.minus(LOOK_AFTER))).query(InDoubt.class).list();
            rows.forEach(this::reconcile);
        } catch (RuntimeException e) {
            log.warn("sweep failed, the next one retries: {}", e.getMessage());
        }
    }

    void reconcile(InDoubt u) {
        if (u.channel().equals("push")) {
            // APNs and FCM have no lookup; a resend with the same collapse ID merges on the device.
            requeue(u, "resent_same_collapse_id");
            return;
        }
        Optional<String> found = providers.get(u.provider()).lookup(u.id());
        if (found.isPresent()) {
            db.sql("UPDATE deliveries SET state = 'sent', reason = 'found_by_lookup', provider_message_id = ? WHERE id = ? AND state = 'unknown'")
                    .params(found.get(), u.id()).update();
        } else if (RESEND_WHEN_IN_DOUBT.contains(u.category())) {
            requeue(u, "not_found_resent");
        } else {
            db.sql("UPDATE deliveries SET state = 'failed', reason = 'unknown_outcome' WHERE id = ? AND state = 'unknown'")
                    .param(u.id()).update();
        }
    }

    private void requeue(InDoubt u, String reason) {
        int n = db.sql("UPDATE deliveries SET state = 'queued', reason = ?, queued_at = ? WHERE id = ? AND state = 'unknown'")
                .params(reason, Notifications.ts(clock.instant()), u.id()).update();
        if (n == 1) lanes.publish(u.id(), u.lane());
    }
}
