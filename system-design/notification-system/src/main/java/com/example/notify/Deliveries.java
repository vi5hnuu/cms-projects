package com.example.notify;

import com.example.notify.SendResult.ContactDead;
import com.example.notify.SendResult.NoAnswer;
import com.example.notify.SendResult.OptedOut;
import com.example.notify.SendResult.Rejected;
import com.example.notify.SendResult.RetryLater;
import com.example.notify.SendResult.Sent;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The delivery state machine in PostgreSQL. Every transition out of 'sending' is guarded by the state. */
@Component
public class Deliveries {
    private final JdbcClient db;
    private final Clock clock;
    private final Retries retries;
    private final Contacts contacts;
    private final Preferences preferences;
    private final DeadLetters deadLetters;
    private final JsonMapper json;

    Deliveries(JdbcClient db, Clock clock, Retries retries, Contacts contacts, Preferences preferences,
               DeadLetters deadLetters, JsonMapper json) {
        this.db = db;
        this.clock = clock;
        this.retries = retries;
        this.contacts = contacts;
        this.preferences = preferences;
        this.deadLetters = deadLetters;
        this.json = json;
    }

    /**
     * Only one claim can win: a duplicate task, or a second worker holding the same task, gets nothing back
     * (article 293, deep dive 1). Returns the delivery joined with what sending it needs.
     */
    public Optional<Delivery> claim(long deliveryId) {
        return db.sql("""
                WITH c AS (
                  UPDATE deliveries SET state = 'sending', attempts = attempts + 1, claimed_at = :now
                  WHERE id = :id AND state IN ('queued', 'retrying') AND not_before <= :now
                  RETURNING *)
                SELECT c.id, c.notification_id, c.contact_id, n.user_id, n.type, c.category, c.channel, c.provider,
                       c.lane, k.address, u.locale, n.data::text AS data, c.attempts, c.expires_at
                FROM c JOIN notifications n ON n.id = c.notification_id
                       JOIN contacts k ON k.contact_id = c.contact_id
                       JOIN users u ON u.user_id = n.user_id""")
                .param("id", deliveryId).param("now", Notifications.ts(clock.instant()))
                .query(this::delivery).optional();
    }

    @Transactional
    public void record(Delivery d, SendResult r) {
        switch (r) {
            case Sent s        -> markSent(d, s.providerMessageId());
            case RetryLater t  -> retries.schedule(d, t.after());       // 'retrying' row; the scheduler requeues it
            case NoAnswer n    -> markUnknown(d);                       // the sweeper reconciles it
            case ContactDead x -> { contacts.invalidate(d.contactId(), x.reason()); markFailed(d, x.reason()); }
            case OptedOut o    -> { preferences.recordProviderOptOut(d); markSuppressed(d); }
            case Rejected x    -> deadLetters.publish(d, x.reason());   // our bug: dead-letter topic, alert, fix
        }
    }

    public void markSent(Delivery d, String providerMessageId) {
        db.sql("UPDATE deliveries SET state = 'sent', provider_message_id = ? WHERE id = ? AND state = 'sending'")
                .params(providerMessageId, d.id()).update();
    }

    public void markUnknown(Delivery d) {
        transition(d, "unknown", "no_answer");
    }

    public void markFailed(Delivery d, String reason) {
        transition(d, "failed", reason);
    }

    public void markExpired(Delivery d) {
        transition(d, "expired", "expired_before_send");
    }

    public void markSuppressed(Delivery d) {
        transition(d, "suppressed", "opted_out");
    }

    private void transition(Delivery d, String state, String reason) {
        db.sql("UPDATE deliveries SET state = ?, reason = ? WHERE id = ? AND state = 'sending'")
                .params(state, reason, d.id()).update();
    }

    private Delivery delivery(ResultSet rs, int row) throws SQLException {
        Map<String, Object> data = json.readValue(rs.getString("data"), new TypeReference<>() {});
        return new Delivery(rs.getLong("id"), rs.getLong("notification_id"), rs.getLong("contact_id"),
                rs.getString("user_id"), rs.getString("type"), rs.getString("category"), rs.getString("channel"),
                rs.getString("provider"), rs.getString("lane"), rs.getString("address"), rs.getString("locale"),
                data, rs.getInt("attempts"), rs.getTimestamp("expires_at").toInstant());
    }
}
