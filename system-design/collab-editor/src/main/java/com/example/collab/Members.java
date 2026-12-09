package com.example.collab;

import java.util.Locale;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Who may do what in a document, and which user owns each CRDT client ID. */
@Component
public class Members {
    private final JdbcClient jdbc;

    public Members(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Role> role(String docId, String user) {
        return jdbc.sql("SELECT role FROM doc_members WHERE doc_id = ? AND user_id = ?").params(docId, user)
                .query(String.class).optional().map(r -> Role.valueOf(r.toUpperCase(Locale.ROOT)));
    }

    /**
     * Registers a client ID to a user, or confirms it is already theirs. False if another user holds it:
     * two clients creating characters under one ID could make two different characters with the same ID.
     */
    public boolean registerClientId(String clientId, String user) {
        jdbc.sql("INSERT INTO client_ids VALUES (?, ?) ON CONFLICT DO NOTHING").params(clientId, user).update();
        return jdbc.sql("SELECT user_id FROM client_ids WHERE client_id = ?").param(clientId)
                .query(String.class).single().equals(user);
    }
}
