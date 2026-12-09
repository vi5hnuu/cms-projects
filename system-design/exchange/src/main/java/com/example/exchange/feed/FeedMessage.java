package com.example.exchange.feed;

import com.example.exchange.Side;

/**
 * One Level 3 (market by order) message: a change to one order, numbered gap-free on its channel.
 * ADD carries side, price and quantity; EXECUTE and REDUCE carry the quantity taken off; DELETE removes the order.
 * No member names: the public feed shows order IDs only.
 */
public record FeedMessage(long sequence, Type type, long orderId, Side side, long price, long qty) {
    public enum Type { ADD, EXECUTE, REDUCE, DELETE }
}
