package com.example.exchange.feed;

import com.example.exchange.Event;
import com.example.exchange.Side;
import com.example.exchange.feed.FeedMessage.Type;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns the engine's outputs into Level 3 messages, numbered gap-free on one channel, one packet per input.
 * It keeps every message (to answer retransmission requests) and its own copy of the book (for snapshots).
 * An incoming order that trades at once appears only as executions of the resting orders.
 */
public final class FeedPublisher {
    private final List<FeedMessage> sent = new ArrayList<>();    // sent.get(i) has sequence i + 1
    private final MarketBook book = new MarketBook();

    public FeedPacket publish(List<Event> events) {
        long first = sent.size() + 1;
        List<FeedMessage> packet = new ArrayList<>();
        for (Event e : events) {
            FeedMessage m = switch (e) {
                case Event.Rested r -> msg(Type.ADD, r.orderId(), r.side(), r.price(), r.qty());
                case Event.Trade t -> msg(Type.EXECUTE, t.restingOrder(), null, 0, t.qty());
                case Event.Reduced r -> book.qty(r.orderId()) == r.qty() ? null
                        : msg(Type.REDUCE, r.orderId(), null, 0, book.qty(r.orderId()) - r.qty());
                case Event.Cancelled c -> msg(Type.DELETE, c.orderId(), null, 0, 0);
                case Event.Replaced r -> msg(Type.DELETE, r.orderId(), null, 0, 0);   // re-added if it rests
                case Event.Killed _, Event.RemainderCancelled _, Event.Rejected _ -> null;   // never in the book
            };
            if (m == null) continue;
            book.apply(m);
            sent.add(m);
            packet.add(m);
        }
        return new FeedPacket(first, List.copyOf(packet));
    }

    private FeedMessage msg(Type type, long orderId, Side side, long price, long qty) {
        return new FeedMessage(sent.size() + 1, type, orderId, side, price, qty);
    }

    /** Sent when nothing happens, so a reader that lost the last packet notices. */
    public FeedPacket heartbeat() {
        return new FeedPacket(sent.size() + 1, List.of());
    }

    /** The retransmission server's answer for {@code from..to}. */
    public FeedPacket resend(long from, long to) {
        return new FeedPacket(from, List.copyOf(sent.subList((int) from - 1, (int) to)));
    }

    /** The snapshot service: copies the current book into {@code target}, returns the last sequence it includes. */
    public long snapshot(MarketBook target) {
        target.copyFrom(book);
        return sent.size();
    }

    public MarketBook book() {
        return book;
    }
}
