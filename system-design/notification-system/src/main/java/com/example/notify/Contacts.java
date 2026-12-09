package com.example.notify;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Addresses the provider says are dead (410 Unregistered, hard bounce) are never chosen again. */
@Component
public class Contacts {
    private final JdbcClient db;

    Contacts(JdbcClient db) {
        this.db = db;
    }

    public void invalidate(long contactId, String reason) {
        db.sql("UPDATE contacts SET status = 'invalid', invalid_reason = ? WHERE contact_id = ?")
                .params(reason, contactId).update();
    }
}
