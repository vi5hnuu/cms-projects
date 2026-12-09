package com.example.exchange;

import com.example.exchange.InboundMessage.Cancel;
import com.example.exchange.InboundMessage.NewOrder;
import com.example.exchange.InboundMessage.Replace;
import java.util.ArrayList;
import java.util.List;

/**
 * Price-time priority matching for one symbol: best price first, oldest order first within a price,
 * trades at the resting order's price. Single-threaded and deterministic: its only inputs are the
 * sequenced messages, in sequence order. Order IDs, trade IDs and output sequence numbers are counters,
 * and times come from the input record, so the same input log always gives the same outputs.
 */
public final class MatchingEngine implements Engine {
    private final OrderBook book = new OrderBook();
    private final List<Event> events = new ArrayList<>();
    private long nextOrderId = 1, nextTradeId = 1, nextOutSeq = 1;
    private SequencedMessage current;      // the input being processed: source of inputSeq and time

    @Override
    public void onMessage(SequencedMessage m) {
        current = m;
        switch (m.body()) {
            case NewOrder n -> match(new Order(nextOrderId++, n.member(), n.side(), n.qty(), n.price(), n.tif()));
            case Cancel c -> cancel(c.orderId());
            case Replace r -> replace(r);
        }
    }

    /** The outputs produced since the last call, in order. */
    public List<Event> takeEvents() {
        List<Event> out = List.copyOf(events);
        events.clear();
        return out;
    }

    public OrderBook book() {
        return book;
    }

    private void match(Order o) {
        if (o.tif == TimeInForce.FOK) {                     // fill or kill: all of it now, or nothing at all
            long available = book.available(o, o.qty);
            if (available < o.qty) {
                events.add(new Event.Killed(nextOutSeq++, seq(), time(), o.id, o.qty, available));
                return;
            }
        }
        Side other = o.side.opposite();
        Order r;
        while (o.qty > 0 && (r = book.oldest(other)) != null && o.crosses(r.price)) {
            long q = Math.min(o.qty, r.qty);
            long px = r.price;                              // the resting order's price
            o.qty -= q;
            Order buy = o.side == Side.BUY ? o : r, sell = o.side == Side.BUY ? r : o;
            events.add(new Event.Trade(nextOutSeq++, seq(), time(), nextTradeId++, q, px,
                    buy.id, buy.member, sell.id, sell.member, r.id));
            book.take(r, q);                                // removes r when it's used up
        }
        if (o.qty > 0 && o.tif == TimeInForce.DAY) {
            book.add(o);                                    // joins the tail of its price level
            events.add(new Event.Rested(nextOutSeq++, seq(), time(), o.id, o.member, o.side, o.qty, o.price));
        } else if (o.qty > 0) {
            events.add(new Event.RemainderCancelled(nextOutSeq++, seq(), time(), o.id, o.qty, o.tif));
        }
    }

    private void cancel(long orderId) {
        Order o = book.find(orderId);
        if (o == null) {                                    // already filled or cancelled: too late
            events.add(new Event.Rejected(nextOutSeq++, seq(), time(), "cancel", orderId));
            return;
        }
        book.remove(o);
        events.add(new Event.Cancelled(nextOutSeq++, seq(), time(), orderId));
    }

    private void replace(Replace r) {
        Order o = book.find(r.orderId());
        if (o == null) {
            events.add(new Event.Rejected(nextOutSeq++, seq(), time(), "replace", r.orderId()));
            return;
        }
        if (r.price() == o.price && r.qty() <= o.qty) {     // smaller, same price: keeps its place
            book.take(o, o.qty - r.qty());
            events.add(new Event.Reduced(nextOutSeq++, seq(), time(), o.id, r.qty()));
        } else {                                            // bigger or repriced: back of the queue, as if new
            book.remove(o);
            o.qty = r.qty();
            o.price = r.price();
            events.add(new Event.Replaced(nextOutSeq++, seq(), time(), o.id, o.qty, o.price));
            match(o);
        }
    }

    private long seq() {
        return current.sequence();
    }

    private long time() {
        return current.timestampNanos();
    }
}
