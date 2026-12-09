package com.example.chat;

import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The message service's send: dedupe, number, store and record the event, all in one transaction. */
@Service
public class SendService {
    private final Conversations conversations;
    private final Members members;
    private final Messages messages;
    private final Outbox outbox;

    SendService(Conversations conversations, Members members, Messages messages, Outbox outbox) {
        this.conversations = conversations;
        this.members = members;
        this.messages = messages;
        this.outbox = outbox;
    }

    @Transactional
    public Accepted send(SendCommand c) {
        conversations.lockForUpdate(c.conversationId());                  // SELECT ... FOR UPDATE
        members.requireMember(c.conversationId(), c.senderId());
        Optional<Long> earlier = messages.findSeq(c.conversationId(), c.deviceId(), c.clientMsgId());
        if (earlier.isPresent()) return Accepted.of(c, earlier.get());    // a retry: same seq, nothing new
        long seq = conversations.nextSeq(c.conversationId());             // last_seq + 1, still locked
        messages.insert(c.conversationId(), seq, c);
        outbox.append(MessageStored.of(c, seq));                          // drives delivery, member state, push
        return Accepted.of(c, seq);                                       // the caller answers after commit
    }
}
