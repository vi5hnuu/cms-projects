package com.example.exchange;

/**
 * What a member asks for, after the gateway and risk checks, before it has a sequence number.
 * Prices are integer ticks (4129 = 41.29): floating point can't represent 41.29 exactly.
 */
public sealed interface InboundMessage {

    record NewOrder(String member, Side side, long qty, long price, TimeInForce tif) implements InboundMessage {}

    record Cancel(long orderId) implements InboundMessage {}

    /** Cancel/replace: a smaller quantity at the same price keeps the queue place, anything else loses it. */
    record Replace(long orderId, long qty, long price) implements InboundMessage {}

    default SequencedMessage sequenced(int partition, long sequence, long utcNanos) {
        return new SequencedMessage(partition, sequence, utcNanos, this);
    }
}
