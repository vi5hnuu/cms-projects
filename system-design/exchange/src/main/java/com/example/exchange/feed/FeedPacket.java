package com.example.exchange.feed;

import java.util.List;

/**
 * A packet in the style of MoldUDP64: the sequence number of its first message and the messages.
 * A heartbeat has no messages; its first sequence is the next one to come, so it reveals a lost last packet.
 */
public record FeedPacket(long firstSequence, List<FeedMessage> messages) {

    public long lastSequence() {
        return firstSequence + messages.size() - 1;
    }

    /** The messages numbered {@code sequence} and later. */
    public List<FeedMessage> messagesFrom(long sequence) {
        return messages.subList((int) (sequence - firstSequence), messages.size());
    }
}
