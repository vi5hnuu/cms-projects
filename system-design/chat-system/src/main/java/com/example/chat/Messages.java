package com.example.chat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class Messages {
    private final JdbcClient db;

    Messages(JdbcClient db) {
        this.db = db;
    }

    /** The seq an earlier attempt of this message got, if any: the dedupe check of a retry. */
    Optional<Long> findSeq(String conversationId, String deviceId, String clientMsgId) {
        return db.sql("SELECT seq FROM messages WHERE conversation_id = ? AND sender_device = ? AND client_msg_id = ?")
                .params(conversationId, deviceId, clientMsgId).query(Long.class).optional();
    }

    void insert(String conversationId, long seq, SendCommand c) {
        db.sql("""
                INSERT INTO messages (conversation_id, seq, sender_id, sender_device, client_msg_id, kind, ref_seq, body)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(conversationId, seq, c.senderId(), c.deviceId(), c.clientMsgId(), c.kind(), c.refSeq(),
                        c.body().getBytes(StandardCharsets.UTF_8))
                .update();
    }

    /** Keyset page forwards from a seq: how a device fills what it lacks after a sync or a gap. */
    List<MessageStored> after(String conversationId, long afterSeq, int limit) {
        return db.sql("""
                SELECT conversation_id, seq, sender_id, sender_device, kind, ref_seq, convert_from(body, 'UTF8') AS body
                FROM messages WHERE conversation_id = ? AND seq > ? ORDER BY seq LIMIT ?""")
                .params(conversationId, afterSeq, limit).query(MessageStored.class).list();
    }
}
