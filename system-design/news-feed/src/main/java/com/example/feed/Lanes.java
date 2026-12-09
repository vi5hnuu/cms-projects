package com.example.feed;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The fan-out lanes as one PostgreSQL table, standing in for three Kafka topics. Workers always take
 * the oldest task of the fresh lane first, then late, then changes: fresh posts never queue behind a
 * backlog, and cleanup only gets leftover capacity (article 297).
 */
@Component
class Lanes {
    static final String FRESH = "fanout-fresh";
    static final String LATE = "fanout-late";
    static final String CHANGES = "fanout-changes";
    static final List<String> PRIORITY = List.of(FRESH, LATE, CHANGES);

    private final JdbcClient db;
    private final JsonMapper json;

    Lanes(JdbcClient db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    void send(String lane, String key, PostEvent e) {
        insert(lane, key, "post", e);
    }

    void send(String lane, String key, GraphEvent e) {
        insert(lane, key, "graph", e);
    }

    private void insert(String lane, String key, String kind, Object event) {
        db.sql("INSERT INTO fanout_queue (lane, key, kind, payload) VALUES (?, ?, ?, ?::jsonb)")
                .params(lane, key, kind, json.writeValueAsString(event)).update();
    }

    /** Locks the next task in priority order; the caller's transaction deletes it when done. */
    Optional<Task> claimNext() {
        for (String lane : PRIORITY) {
            Optional<Task> t = db.sql("""
                    SELECT id, kind, payload::text FROM fanout_queue WHERE lane = ?
                    ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED""").param(lane)
                    .query((rs, n) -> new Task(rs.getLong(1), lane, json.readValue(rs.getString(3), type(rs.getString(2)))))
                    .optional();
            if (t.isPresent()) return t;
        }
        return Optional.empty();
    }

    private static Class<?> type(String kind) {
        return kind.equals("post") ? PostEvent.class : GraphEvent.class;
    }

    void done(Task t) {
        db.sql("DELETE FROM fanout_queue WHERE id = ?").param(t.id()).update();
    }

    int pending(String lane) {
        return db.sql("SELECT count(*) FROM fanout_queue WHERE lane = ?").param(lane).query(Integer.class).single();
    }

    record Task(long id, String lane, Object event) {
    }
}
