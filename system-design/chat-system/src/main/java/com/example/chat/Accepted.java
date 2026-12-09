package com.example.chat;

/** The server's answer to a send: the message's place in its conversation. */
public record Accepted(String clientMsgId, String conversationId, long seq) {
    static Accepted of(SendCommand c, long seq) {
        return new Accepted(c.clientMsgId(), c.conversationId(), seq);
    }
}
