package com.example.exchange;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * One symbol's book: price levels sorted per side (best first), a FIFO queue per level, and an index
 * from order ID to order. Add and match are O(1) (O(log L) for a new level); cancel is index -> node -> unlink.
 * The index is only looked up, never iterated, so its hash order can't leak into the outputs.
 */
public final class OrderBook {
    private final NavigableMap<Long, PriceLevel> bids = new TreeMap<>(Comparator.reverseOrder());
    private final NavigableMap<Long, PriceLevel> asks = new TreeMap<>();
    private final Map<Long, Order> index = new HashMap<>();

    /** A price level as seen from outside: price, total quantity, order IDs oldest first. */
    public record Level(long price, long qty, List<Long> orders) {}

    private NavigableMap<Long, PriceLevel> side(Side s) {
        return s == Side.BUY ? bids : asks;
    }

    void add(Order o) {
        side(o.side).computeIfAbsent(o.price, PriceLevel::new).append(o);
        index.put(o.id, o);
    }

    void remove(Order o) {
        PriceLevel level = o.level;
        level.unlink(o);
        index.remove(o.id);
        if (level.isEmpty()) side(o.side).remove(level.price);
    }

    Order find(long orderId) {
        return index.get(orderId);
    }

    /** The oldest order at the best price on this side, or null. */
    Order oldest(Side s) {
        Map.Entry<Long, PriceLevel> best = side(s).firstEntry();
        return best == null ? null : best.getValue().head;
    }

    /** Takes {@code qty} off a resting order (a fill or a reduction); removes it when nothing is left. */
    void take(Order o, long qty) {
        o.qty -= qty;
        o.level.totalQty -= qty;
        if (o.qty == 0) remove(o);
    }

    /** How much an incoming order could trade with right now on the other side (stops counting at {@code wanted}). */
    long available(Order incoming, long wanted) {
        long sum = 0;
        for (PriceLevel level : side(incoming.side.opposite()).values()) {
            if (!incoming.crosses(level.price) || sum >= wanted) break;
            sum += level.totalQty;
        }
        return sum;
    }

    public List<Level> levels(Side s) {
        return side(s).values().stream().map(l -> new Level(l.price, l.totalQty, l.orderIds())).toList();
    }
}
