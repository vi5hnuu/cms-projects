package com.example.exchange;

/** A resting order: a node of its price level's doubly linked queue, so it can be unlinked in O(1). */
final class Order {
    final long id;
    final String member;
    final Side side;
    final TimeInForce tif;
    long price;
    long qty;              // remaining quantity
    Order prev, next;      // neighbours in the queue, oldest first
    PriceLevel level;

    Order(long id, String member, Side side, long qty, long price, TimeInForce tif) {
        this.id = id;
        this.member = member;
        this.side = side;
        this.qty = qty;
        this.price = price;
        this.tif = tif;
    }

    /** May this incoming order trade with a resting order at {@code restingPrice}? */
    boolean crosses(long restingPrice) {
        return side == Side.BUY ? restingPrice <= price : restingPrice >= price;
    }
}
