package com.example.chat;

/** A send frame plus who sent it (the gateway knows the user and device of the connection). */
public record SendCommand(String conversationId, String senderId, String deviceId,
                          String clientMsgId, String kind, Long refSeq, String body) {
}
