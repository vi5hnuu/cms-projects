package com.example.notify;

import com.example.notify.AcceptController.DeliveryView;
import com.example.notify.AcceptController.NotificationView;
import com.example.notify.AcceptController.SendRequest;
import com.example.notify.NotifyProperties.NotificationType;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/** Accepting a request: the notification row and its outbox row commit together (article 293, deep dive 1). */
@Service
public class Notifications {
    private final JdbcClient db;
    private final NotifyProperties props;
    private final JsonMapper json;
    private final Clock clock;

    Notifications(JdbcClient db, NotifyProperties props, JsonMapper json, Clock clock) {
        this.db = db;
        this.props = props;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public long accept(String caller, String key, SendRequest r) {
        NotificationType type = props.types().get(r.type());
        if (type == null) throw bad("unknown type " + r.type());
        Map<String, Object> data = r.data() == null ? Map.of() : r.data();
        for (String v : type.variables()) {
            if (!data.containsKey(v)) throw bad("type " + r.type() + " needs data." + v);
        }
        boolean userExists = db.sql("SELECT EXISTS (SELECT 1 FROM users WHERE user_id = ?)")
                .param(r.userId()).query(Boolean.class).single();
        if (!userExists) throw bad("unknown user " + r.userId());

        Instant now = clock.instant();
        Instant maxExpiry = now.plus(type.ttl());
        Instant expiresAt = r.expiresAt() != null && r.expiresAt().isBefore(maxExpiry) ? r.expiresAt() : maxExpiry;

        // The unique (caller, idempotency_key) index absorbs a retry: no new row, same ID back.
        Optional<Long> created = db.sql("""
                INSERT INTO notifications (caller, idempotency_key, type, user_id, data, expires_at, created_at)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?, ?)
                ON CONFLICT (caller, idempotency_key) DO NOTHING RETURNING id""")
                .params(caller, key, r.type(), r.userId(), json.writeValueAsString(data),
                        ts(expiresAt), ts(now))
                .query(Long.class).optional();
        if (created.isEmpty()) {
            return db.sql("SELECT id FROM notifications WHERE caller = ? AND idempotency_key = ?")
                    .params(caller, key).query(Long.class).single();
        }
        db.sql("INSERT INTO outbox (topic, key, payload) VALUES (?, ?, ?)")
                .params(Topics.REQUESTS, r.userId(), created.get().toString()).update();
        return created.get();
    }

    public NotificationView view(long id) {
        record Head(String type, String userId) {}
        Head head = db.sql("SELECT type, user_id FROM notifications WHERE id = ?").param(id)
                .query((rs, n) -> new Head(rs.getString(1), rs.getString(2))).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no notification " + id));
        var deliveries = db.sql("""
                SELECT d.id, d.channel, c.address, d.lane, d.state, d.reason, d.attempts, d.not_before
                FROM deliveries d JOIN contacts c USING (contact_id)
                WHERE d.notification_id = ? ORDER BY d.id""").param(id)
                .query((rs, n) -> new DeliveryView(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getInt(7),
                        rs.getTimestamp(8).toInstant()))
                .list();
        return new NotificationView(id, head.type(), head.userId(), deliveries);
    }

    static java.sql.Timestamp ts(Instant i) {
        return java.sql.Timestamp.from(i);
    }

    private static ResponseStatusException bad(String detail) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
    }
}
