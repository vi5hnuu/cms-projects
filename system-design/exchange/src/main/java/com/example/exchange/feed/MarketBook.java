package com.example.exchange.feed;

import com.example.exchange.Side;
import java.util.Map;
import java.util.TreeMap;

/**
 * A book rebuilt from Level 3 messages, as a feed reader keeps it: order ID -> side, price, quantity.
 * Applying a message for an order it never saw throws, which is what applying past a gap would do.
 */
public final class MarketBook {
    public record Entry(Side side, long price, long qty) {}

    private final TreeMap<Long, Entry> orders = new TreeMap<>();

    public void apply(FeedMessage m) {
        switch (m.type()) {
            case ADD -> orders.put(m.orderId(), new Entry(m.side(), m.price(), m.qty()));
            case EXECUTE, REDUCE -> {
                Entry e = known(m);
                if (e.qty() == m.qty()) orders.remove(m.orderId());
                else orders.put(m.orderId(), new Entry(e.side(), e.price(), e.qty() - m.qty()));
            }
            case DELETE -> {
                known(m);
                orders.remove(m.orderId());
            }
        }
    }

    private Entry known(FeedMessage m) {
        Entry e = orders.get(m.orderId());
        if (e == null) throw new IllegalStateException("message " + m.sequence() + " for unknown order " + m.orderId());
        return e;
    }

    public long qty(long orderId) {
        Entry e = orders.get(orderId);
        return e == null ? 0 : e.qty();
    }

    public void copyFrom(MarketBook other) {
        orders.clear();
        orders.putAll(other.orders);
    }

    public Map<Long, Entry> orders() {
        return Map.copyOf(orders);
    }

    public int size() {
        return orders.size();
    }
}
