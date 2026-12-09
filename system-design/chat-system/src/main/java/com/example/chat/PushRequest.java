package com.example.chat;

/** A doorbell, not the message: the phone wakes, connects and syncs. Collapse key = the conversation. */
public record PushRequest(String userId, String conversationId, long seq) {
    static PushRequest of(Member m, MessageStored e) {
        return new PushRequest(m.userId(), e.conversationId(), e.seq());
    }
}
