package com.example.collab;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Test documents: each test gets its own, so tests never share a log. */
final class Docs {
    private Docs() {}

    /** Creates an empty document; members are "user:role" pairs. Returns its ID. */
    static String create(JdbcClient jdbc, String... members) {
        String id = "d-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("INSERT INTO documents (doc_id, title) VALUES (?, 'test')").param(id).update();
        for (String m : members) {
            String[] um = m.split(":");
            jdbc.sql("INSERT INTO doc_members VALUES (?, ?, ?)").params(id, um[0], um[1]).update();
        }
        return id;
    }

    static long rows(JdbcClient jdbc, String docId) {
        return jdbc.sql("SELECT count(*) FROM doc_updates WHERE doc_id = ?").param(docId).query(Long.class).single();
    }

    /** A client ID nobody else has used: client_ids is global, the tests share one database. */
    static String clientId(String user) {
        return user + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
