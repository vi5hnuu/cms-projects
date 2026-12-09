package com.example.exchange;

/**
 * One record of the engine's output stream. Every record has its own gap-free output sequence number,
 * points back to the input that caused it, and carries that input's time stamp (never a clock reading).
 * {@link #line()} prints it the way the article's Python engine does.
 */
public sealed interface Event {
    long outSeq();

    long inputSeq();

    long time();

    String line();

    record Trade(long outSeq, long inputSeq, long time, long tradeId, long qty, long price,
                 long buyOrder, String buyMember, long sellOrder, String sellMember, long restingOrder) implements Event {
        public String line() {
            return "trade " + tradeId + ": " + qty + " @ " + px(price) + "  buy #" + buyOrder + " " + buyMember
                    + "  sell #" + sellOrder + " " + sellMember;
        }
    }

    record Rested(long outSeq, long inputSeq, long time, long orderId, String member, Side side, long qty, long price)
            implements Event {
        public String line() {
            return "order " + orderId + " rests: " + qty + " @ " + px(price);
        }
    }

    record Killed(long outSeq, long inputSeq, long time, long orderId, long qty, long available) implements Event {
        public String line() {
            return "order " + orderId + " killed: FOK for " + qty + ", only " + available + " available";
        }
    }

    record RemainderCancelled(long outSeq, long inputSeq, long time, long orderId, long qty, TimeInForce tif)
            implements Event {
        public String line() {
            return "order " + orderId + " remainder " + qty + " cancelled (" + tif + ")";
        }
    }

    record Cancelled(long outSeq, long inputSeq, long time, long orderId) implements Event {
        public String line() {
            return "order " + orderId + " cancelled";
        }
    }

    /** A cancel or replace for an order that is no longer in the book (already filled: "too late"). */
    record Rejected(long outSeq, long inputSeq, long time, String request, long orderId) implements Event {
        public String line() {
            return request + " " + orderId + " rejected: not in the order book";
        }
    }

    record Reduced(long outSeq, long inputSeq, long time, long orderId, long qty) implements Event {
        public String line() {
            return "order " + orderId + " reduced to " + qty + ", keeps its place";
        }
    }

    record Replaced(long outSeq, long inputSeq, long time, long orderId, long qty, long price) implements Event {
        public String line() {
            return "order " + orderId + " replaced: " + qty + " @ " + px(price) + ", loses its place";
        }
    }

    /** 4129 ticks of 0.01 -> "41.29". */
    static String px(long ticks) {
        return ticks / 100 + "." + String.format("%02d", ticks % 100);
    }
}
