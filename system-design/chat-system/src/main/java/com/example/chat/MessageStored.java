package com.example.chat;

/** A stored message: the outbox event that drives everything downstream, and a row of a history page. */
public record MessageStored(String conversationId, long seq, String senderId, String senderDevice,
                            String kind, Long refSeq, String body) {
    static MessageStored of(SendCommand c, long seq) {
        return new MessageStored(c.conversationId(), seq, c.senderId(), c.deviceId(), c.kind(), c.refSeq(), c.body());
    }
}
