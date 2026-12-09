package com.example.chat;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Per-user state that answers "what changed since my version?" (article 298, stage 4). Read by SyncService. */
@Repository
public class MemberState {
    private final JdbcClient db;

    MemberState(JdbcClient db) {
        this.db = db;
    }

    /**
     * Moves the member's row to seq and bumps the user's version once. Replay-safe: a seq the row already
     * has changes nothing. Commits on its own (REQUIRES_NEW) before the worker looks up live devices; that
     * order is what makes register-then-sync airtight (see FanOutWorker).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void advance(String userId, String conversationId, long seq) {
        int moved = db.sql("UPDATE members SET last_seq = ? WHERE conversation_id = ? AND user_id = ? AND last_seq < ?")
                .params(seq, conversationId, userId, seq).update();
        if (moved == 0) return;
        long version = db.sql("UPDATE users SET version = version + 1 WHERE user_id = ? RETURNING version")
                .param(userId).query(Long.class).single();
        db.sql("UPDATE members SET changed_version = ? WHERE conversation_id = ? AND user_id = ?")
                .params(version, conversationId, userId).update();
    }
}
