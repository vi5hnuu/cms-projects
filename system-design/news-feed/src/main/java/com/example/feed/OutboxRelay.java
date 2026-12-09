package com.example.feed;

import java.sql.Timestamp;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The transactional outbox (article 175). Post changes append an event in their own transaction; the
 * relay hands events to the LaneRouter, standing in for the Kafka topic post-events. Routing writes to
 * the lane table in the relay's transaction, so an event is routed once or not at all.
 */
@Component
class OutboxRelay {
    private final JdbcClient db;
    private final LaneRouter router;

    OutboxRelay(JdbcClient db, LaneRouter router) {
        this.db = db;
        this.router = router;
    }

    void append(PostEvent e) {
        db.sql("""
                INSERT INTO post_events (type, post_id, author_id, audience, list_id, version, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)""")
                .params(e.type().name(), e.postId(), e.authorId(), e.audience().code(), e.listId(), e.version(),
                        Timestamp.from(e.createdAt()))
                .update();
    }

    /** Routes up to 100 pending events in order; returns how many. */
    @Transactional
    int runOnce() {
        List<Long> ids = new java.util.ArrayList<>();
        db.sql("""
                SELECT id, type, post_id, author_id, audience, list_id, version, created_at FROM post_events
                ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED""")
                .query((rs, n) -> {
                    ids.add(rs.getLong(1));
                    return new PostEvent(PostEvent.Type.valueOf(rs.getString(2)), rs.getLong(3), rs.getString(4),
                            Audience.of(rs.getString(5)), rs.getObject(6, Long.class), rs.getInt(7),
                            rs.getTimestamp(8).toInstant());
                })
                .list().forEach(router::route);
        if (!ids.isEmpty()) db.sql("DELETE FROM post_events WHERE id = ANY(?)").param(ids.toArray(Long[]::new)).update();
        return ids.size();
    }
}
