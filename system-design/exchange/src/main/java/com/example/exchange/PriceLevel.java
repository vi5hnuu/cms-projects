package com.example.exchange;

import java.util.ArrayList;
import java.util.List;

/** All resting orders at one price on one side: a FIFO queue. Join at the tail, match from the head. */
final class PriceLevel {
    final long price;
    long totalQty;
    Order head, tail;

    PriceLevel(long price) {
        this.price = price;
    }

    void append(Order o) {
        o.level = this;
        o.prev = tail;
        o.next = null;
        if (tail == null) head = o; else tail.next = o;
        tail = o;
        totalQty += o.qty;
    }

    void unlink(Order o) {
        if (o.prev == null) head = o.next; else o.prev.next = o.next;
        if (o.next == null) tail = o.prev; else o.next.prev = o.prev;
        totalQty -= o.qty;
        o.prev = o.next = null;
        o.level = null;
    }

    boolean isEmpty() {
        return head == null;
    }

    List<Long> orderIds() {
        List<Long> ids = new ArrayList<>();
        for (Order o = head; o != null; o = o.next) ids.add(o.id);
        return ids;
    }
}
