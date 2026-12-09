package com.example.chat;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class Outbox {
    private final JdbcClient db;
    private final JsonMapper json;

    Outbox(JdbcClient db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    /** Must run inside the send transaction: the event exists if and only if the message does. */
    void append(MessageStored event) {
        db.sql("INSERT INTO outbox (payload) VALUES (?)").param(json.writeValueAsString(event)).update();
    }
}
