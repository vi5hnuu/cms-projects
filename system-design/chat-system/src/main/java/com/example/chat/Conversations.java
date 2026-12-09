package com.example.chat;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class Conversations {
    private final JdbcClient db;

    Conversations(JdbcClient db) {
        this.db = db;
    }

    /** Takes the conversation's row lock until commit: sends to one conversation run one at a time. */
    void lockForUpdate(String conversationId) {
        db.sql("SELECT 1 FROM conversations WHERE conversation_id = ? FOR UPDATE")
                .param(conversationId).query(Integer.class).optional();
    }

    /** last_seq + 1. Only called under the lock, so numbers are handed out in commit order, with no gaps. */
    long nextSeq(String conversationId) {
        return db.sql("UPDATE conversations SET last_seq = last_seq + 1 WHERE conversation_id = ? RETURNING last_seq")
                .param(conversationId).query(Long.class).single();
    }
}
