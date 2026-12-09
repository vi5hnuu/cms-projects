package com.example.payments;

import java.time.Clock;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The transactional outbox (article 175). A relay would publish these rows to Kafka; this project
 * stops at the table, because the point here is that the message commits with the change.
 */
@Repository
public class Outbox {
    private final JdbcClient db;
    private final Clock clock;

    public Outbox(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    public void add(OutboxMessage m) {
        db.sql("INSERT INTO outbox (topic, msg_key, payload, created_at) VALUES (?, ?, ?::jsonb, ?)")
                .params(m.topic(), m.key(), m.payload(), clock.instant().atOffset(ZoneOffset.UTC)).update();
    }
}
