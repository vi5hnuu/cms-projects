package com.example.chat;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class Members {
    private final JdbcClient db;

    Members(JdbcClient db) {
        this.db = db;
    }

    /** Throws for a non-member, and for a conversation that doesn't exist (same answer, no information leak). */
    void requireMember(String conversationId, String userId) {
        boolean member = db.sql("SELECT EXISTS (SELECT 1 FROM members WHERE conversation_id = ? AND user_id = ?)")
                .params(conversationId, userId).query(Boolean.class).single();
        if (!member) throw new NotAMemberException(userId, conversationId);
    }

    List<Member> of(String conversationId) {
        return db.sql("SELECT user_id FROM members WHERE conversation_id = ? ORDER BY user_id")
                .param(conversationId).query(Member.class).list();
    }
}
