package com.example.chat;

public class NotAMemberException extends RuntimeException {
    public NotAMemberException(String userId, String conversationId) {
        super(userId + " is not a member of " + conversationId);
    }
}
