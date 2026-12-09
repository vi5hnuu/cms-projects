package com.example.payments;

import java.time.Clock;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The webhook inbox: event IDs already handled (article 175). */
@Repository
public class Inbox {
    private final JdbcClient db;
    private final Clock clock;

    public Inbox(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    /** True the first time an event ID is seen; false for a duplicate delivery. */
    public boolean record(String eventId) {
        return db.sql("INSERT INTO psp_event (event_id, received_at) VALUES (?, ?) ON CONFLICT DO NOTHING")
                .params(eventId, clock.instant().atOffset(ZoneOffset.UTC)).update() == 1;
    }
}
