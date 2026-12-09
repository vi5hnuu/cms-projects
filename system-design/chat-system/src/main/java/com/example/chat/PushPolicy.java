package com.example.chat;

import org.springframework.stereotype.Component;

/**
 * Whether a member with no connected device gets a push. The project keeps one rule; article 300 adds
 * muted conversations, already-read messages, stale backlogs and large groups.
 */
@Component
public class PushPolicy {
    public boolean shouldPush(Member m, MessageStored e) {
        return !m.userId().equals(e.senderId());
    }
}
