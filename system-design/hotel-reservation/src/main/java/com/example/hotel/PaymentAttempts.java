package com.example.hotel;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Payment attempts: one per confirm key, created in the transaction that moves the hold to confirming. */
@Repository
public class PaymentAttempts {
    /** How long a payment may stay unresolved before we cancel it at the provider. */
    public static final Duration DEADLINE = Duration.ofMinutes(30);

    private static final String SELECT_ATTEMPT = """
            SELECT a.attempt_id, a.reservation_id, a.provider_key, a.amount_minor, a.currency, a.state,
                   a.deadline, r.confirmation_code
            FROM payment_attempt a JOIN reservation r USING (reservation_id)
            """;

    private final JdbcClient db;
    private final Clock clock;

    public PaymentAttempts(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    /**
     * Step 1 of confirm, one transaction: claim the confirm key by inserting the attempt, then move the
     * reservation held -> confirming, only while the hold is live. From the commit on, money may move.
     * A key seen before returns the stored attempt (isRepeat) instead; a concurrent twin waits for us.
     */
    @Transactional
    public Attempt begin(String scope, String key, String reservationId) {
        Instant now = clock.instant();
        Optional<Long> created = db.sql("""
                INSERT INTO payment_attempt (scope, idem_key, reservation_id, provider_key, amount_minor, currency,
                                             state, deadline, created_at)
                SELECT ?, ?, reservation_id, reservation_id || ':confirm', total_minor, currency, 'sent', ?, ?
                  FROM reservation WHERE reservation_id = ?
                ON CONFLICT (scope, idem_key) DO NOTHING
                RETURNING attempt_id""")
                .params(scope, key, Reservations.utc(now.plus(DEADLINE)), Reservations.utc(now), reservationId)
                .query(Long.class).optional();

        if (created.isEmpty()) {                                       // the key exists, or the reservation doesn't
            Attempt earlier = db.sql(SELECT_ATTEMPT + "WHERE a.scope = ? AND a.idem_key = ?")
                    .params(scope, key).query((rs, i) -> attempt(rs, true)).optional()
                    .orElseThrow(() -> notFound(reservationId));
            if (!earlier.reservationId().equals(reservationId)) throw new KeyReuseException(key);
            return earlier;
        }

        int live = db.sql("""
                UPDATE reservation SET status = 'confirming', updated_at = ?
                 WHERE reservation_id = ? AND status = 'held' AND hold_expires_at > ?""")
                .params(Reservations.utc(now), reservationId, Reservations.utc(now)).update();
        if (live == 0) throw notConfirmable(reservationId);           // rolls back the attempt row
        return byId(created.get());
    }

    /** Attempts nobody has settled yet, older than {@code olderThan}: the reconciler's work list. */
    public List<Attempt> unsettled(Instant olderThan, int limit) {
        return db.sql(SELECT_ATTEMPT + """
                WHERE a.state = 'sent' AND a.created_at <= ? AND r.status = 'confirming'
                ORDER BY a.created_at LIMIT ?""")
                .params(Reservations.utc(olderThan), limit).query((rs, i) -> attempt(rs, false)).list();
    }

    private Attempt byId(long attemptId) {
        return db.sql(SELECT_ATTEMPT + "WHERE a.attempt_id = ?")
                .param(attemptId).query((rs, i) -> attempt(rs, false)).single();
    }

    private ApiException notConfirmable(String reservationId) {
        String status = db.sql("SELECT status FROM reservation WHERE reservation_id = ?")
                .param(reservationId).query(String.class).single();
        return switch (status) {
            case "held", "released" -> new ApiException(HttpStatus.CONFLICT, "hold-expired",
                    "The hold has expired; the rooms went back on sale");
            case "confirming" -> new ApiException(HttpStatus.CONFLICT, "confirm-in-progress",
                    "Another confirm is in progress; poll GET /v1/reservations/" + reservationId);
            default -> new ApiException(HttpStatus.CONFLICT, "not-confirmable", "Reservation is " + status);
        };
    }

    private static ApiException notFound(String reservationId) {
        return new ApiException(HttpStatus.NOT_FOUND, "not-found", "No reservation " + reservationId);
    }

    private static Attempt attempt(ResultSet rs, boolean repeat) throws SQLException {
        return new Attempt(rs.getLong("attempt_id"), rs.getString("reservation_id"), rs.getString("provider_key"),
                rs.getLong("amount_minor"), rs.getString("currency"), rs.getString("state"),
                rs.getObject("deadline", OffsetDateTime.class).toInstant(), rs.getString("confirmation_code"), repeat);
    }
}
