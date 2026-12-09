package com.example.chat;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** "What changed since version N?": one indexed query on member state (members_sync index). */
@Service
public class SyncService {
    private final JdbcClient db;

    SyncService(JdbcClient db) {
        this.db = db;
    }

    /** The conversations whose rows changed after the device's synced version, and the version to remember. */
    public Changes changesSince(String userId, long syncedVersion) {
        // One statement, so the version and the rows come from the same snapshot.
        List<Row> rows = db.sql("""
                SELECT u.version, m.conversation_id, m.last_seq
                FROM users u LEFT JOIN members m ON m.user_id = u.user_id AND m.changed_version > ?
                WHERE u.user_id = ? ORDER BY m.changed_version""")
                .params(syncedVersion, userId).query(Row.class).list();
        long version = rows.isEmpty() ? 0 : rows.getFirst().version();
        List<Changes.Item> items = rows.stream().filter(r -> r.conversationId() != null)
                .map(r -> new Changes.Item(r.conversationId(), r.lastSeq())).toList();
        return new Changes(items, version);
    }

    record Row(long version, String conversationId, Long lastSeq) {
    }
}
