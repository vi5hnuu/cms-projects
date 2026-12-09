package com.example.notify;

import com.example.notify.NotifyProperties.NotificationType;
import com.example.notify.NotifyProperties.QuietHoursRule;
import java.sql.Time;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Turns one request into deliveries: type rules, live contacts, settings, fallback, quiet hours
 * (article 292, stage 4). Idempotent: a request read twice creates no new rows (article 293).
 */
@Component
public class Planner {
    private final JdbcClient db;
    private final NotifyProperties props;
    private final Settings settings;
    private final LanePublisher lanes;
    private final TransactionTemplate tx;
    private final Clock clock;

    Planner(JdbcClient db, NotifyProperties props, Settings settings, LanePublisher lanes,
            TransactionTemplate tx, Clock clock) {
        this.db = db;
        this.props = props;
        this.settings = settings;
        this.lanes = lanes;
        this.tx = tx;
        this.clock = clock;
    }

    record Request(long id, String type, String userId, Instant expiresAt, String timeZone,
                   LocalTime quietStart, LocalTime quietEnd) {}

    record Contact(long contactId, String channel, String address) {}

    record Task(long deliveryId, String lane) {}

    @KafkaListener(topics = Topics.REQUESTS, groupId = "planners")
    void onRequest(String notificationId) {
        List<Task> tasks = tx.execute(s -> plan(Long.parseLong(notificationId)));
        // Published after the commit. A crash in between leaves rows 'queued'; the scheduler republishes them.
        tasks.forEach(t -> lanes.publish(t.deliveryId(), t.lane()));
    }

    List<Task> plan(long notificationId) {
        Request r = db.sql("""
                SELECT n.id, n.type, n.user_id, n.expires_at, u.time_zone, u.quiet_start, u.quiet_end
                FROM notifications n JOIN users u USING (user_id) WHERE n.id = ?""")
                .param(notificationId)
                .query((rs, i) -> new Request(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getTimestamp(4).toInstant(), rs.getString(5), time(rs.getTime(6)), time(rs.getTime(7))))
                .single();
        NotificationType type = props.types().get(r.type());
        Instant now = clock.instant();

        List<Contact> live = db.sql("""
                SELECT contact_id, channel, address FROM contacts
                WHERE user_id = ? AND status = 'active' ORDER BY contact_id""")
                .param(r.userId()).query(Contact.class).list();
        List<Contact> allowed = live.stream()
                .filter(c -> type.channels().contains(c.channel()) || c.channel().equals(type.fallback()))
                .filter(c -> settings.allowed(r.userId(), type.category(), c.channel()))
                .toList();
        List<Contact> primary = allowed.stream().filter(c -> type.channels().contains(c.channel())).toList();
        List<Contact> chosen = primary.isEmpty() ? allowed : primary;   // fallback only if nothing else is allowed

        Instant notBefore = now;
        if (type.quietHours() == QuietHoursRule.DEFER && r.quietStart() != null) {
            notBefore = QuietHours.releaseAt(now, ZoneId.of(r.timeZone()), r.quietStart(), r.quietEnd());
        }
        String state = notBefore.isAfter(now) ? "scheduled" : "queued";

        for (Contact c : chosen) {
            db.sql("""
                    INSERT INTO deliveries (notification_id, contact_id, channel, provider, lane, category, state,
                                            not_before, expires_at, queued_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (notification_id, contact_id) DO NOTHING""")
                    .params(r.id(), c.contactId(), c.channel(), provider(c), Topics.lane(c.channel(), type.priority()),
                            type.category(), state, Notifications.ts(notBefore), Notifications.ts(r.expiresAt()),
                            state.equals("queued") ? Notifications.ts(now) : null)
                    .update();
        }
        // Every delivery still waiting to be sent, whether created now or by an earlier, crashed attempt.
        return db.sql("SELECT id AS delivery_id, lane FROM deliveries WHERE notification_id = ? AND state = 'queued'")
                .param(r.id()).query(Task.class).list();
    }

    static String provider(Contact c) {
        return switch (c.channel()) {
            case "push" -> c.address().startsWith("apns:") ? "apns" : "fcm";
            default -> c.channel();   // one SMS provider, one email service
        };
    }

    private static LocalTime time(Time t) {
        return t == null ? null : t.toLocalTime();
    }
}
