package com.example.hotel;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Appends events to the outbox table. Callers are inside a transaction, so the event commits or rolls
 * back with the change. Publishing (a relay to Kafka) is left out: see article 175.
 */
@Repository
public class Outbox {
    private final JdbcClient db;
    private final JsonMapper json;
    private final Clock clock;

    public Outbox(JdbcClient db, JsonMapper json, Clock clock) {
        this.db = db;
        this.json = json;
        this.clock = clock;
    }

    public void append(ReservationEvent event) {
        db.sql("""
                INSERT INTO outbox (event_id, aggregate_id, event_type, payload, created_at)
                VALUES (?, ?, ?, ?::jsonb, ?)""")
                .params(UUID.randomUUID(), event.reservationId(), event.getClass().getSimpleName(),
                        json.writeValueAsString(event), clock.instant().atOffset(ZoneOffset.UTC))
                .update();
    }
}
