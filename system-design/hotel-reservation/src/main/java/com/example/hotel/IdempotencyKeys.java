package com.example.hotel;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Idempotency keys for holds, claimed and completed inside the hold's own transaction. */
@Repository
public class IdempotencyKeys {
    private final JdbcClient db;
    private final Reservations reservations;
    private final Clock clock;

    public IdempotencyKeys(JdbcClient db, Reservations reservations, Clock clock) {
        this.db = db;
        this.reservations = reservations;
        this.clock = clock;
    }

    /**
     * Claims the key for this request. Empty means "first time: go ahead". If a concurrent request holds
     * the same key in an open transaction, the INSERT waits for it: when that one commits, the insert
     * conflicts and we return its hold; when it rolls back (sold out), the insert succeeds and this request
     * makes its own attempt. The same key with a different fingerprint throws (422).
     */
    public Optional<Hold> claim(String scope, String key, String fingerprint) {
        int inserted = db.sql("""
                INSERT INTO idempotency_key (scope, key, request_hash, created_at) VALUES (?, ?, ?, ?)
                ON CONFLICT (scope, key) DO NOTHING""")
                .params(scope, key, fingerprint, clock.instant().atOffset(ZoneOffset.UTC))
                .update();
        if (inserted == 1) return Optional.empty();

        record Stored(String requestHash, String reservationId) { }
        Stored stored = db.sql("SELECT request_hash, reservation_id FROM idempotency_key WHERE scope = ? AND key = ?")
                .params(scope, key).query(Stored.class).single();
        if (!stored.requestHash().equals(fingerprint)) throw new KeyReuseException(key);
        return Optional.of(reservations.findHold(stored.reservationId()));
    }

    /** Records the answer, still inside the transaction that made it. */
    public void complete(String scope, String key, Hold hold) {
        db.sql("UPDATE idempotency_key SET reservation_id = ? WHERE scope = ? AND key = ?")
                .params(hold.reservationId(), scope, key).update();
    }
}
