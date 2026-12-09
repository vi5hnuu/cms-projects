package com.example.exchange;

import static com.example.exchange.Side.BUY;
import static com.example.exchange.Side.SELL;
import static com.example.exchange.TimeInForce.DAY;
import static com.example.exchange.TimeInForce.FOK;
import static com.example.exchange.TimeInForce.IOC;

import com.example.exchange.InboundMessage.Cancel;
import com.example.exchange.InboundMessage.NewOrder;
import com.example.exchange.InboundMessage.Replace;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Inputs shared by the tests: the article's 15 VLQR messages and seeded random order flow. */
final class Fixtures {
    private Fixtures() {}

    /** Article 349's runnable, message for message. Order IDs are assigned 1, 2, 3... in arrival order. */
    static final List<InboundMessage> ARTICLE = List.of(
            new NewOrder("TIDE", SELL, 300, 4128, DAY), new NewOrder("TIDE", BUY, 400, 4125, DAY),
            new NewOrder("NGPF", SELL, 200, 4130, DAY), new NewOrder("LARK", BUY, 150, 4126, DAY),
            new NewOrder("MERI", SELL, 100, 4128, DAY), new NewOrder("TIDE", SELL, 100, 4129, DAY),
            new NewOrder("LARK", BUY, 550, 4129, DAY),      // crosses: sweeps three asks, rests 50
            new Replace(2, 250, 4125),                       // TIDE shrinks its bid
            new NewOrder("MERI", BUY, 200, 4125, DAY),
            new Replace(2, 600, 4125),                       // TIDE grows it again
            new NewOrder("NGPF", SELL, 700, 4100, IOC),      // aggressive sell, nothing may rest
            new NewOrder("LARK", BUY, 300, 4130, FOK),
            new NewOrder("LARK", BUY, 300, 4130, IOC),
            new Cancel(7),                                   // already filled: too late
            new NewOrder("TIDE", SELL, 400, 4131, DAY));

    /** The article runnable's printed output. */
    static final List<String> ARTICLE_LINES = List.of(
            "order 1 rests: 300 @ 41.28", "order 2 rests: 400 @ 41.25", "order 3 rests: 200 @ 41.30",
            "order 4 rests: 150 @ 41.26", "order 5 rests: 100 @ 41.28", "order 6 rests: 100 @ 41.29",
            "trade 1: 300 @ 41.28  buy #7 LARK  sell #1 TIDE",
            "trade 2: 100 @ 41.28  buy #7 LARK  sell #5 MERI",
            "trade 3: 100 @ 41.29  buy #7 LARK  sell #6 TIDE",
            "order 7 rests: 50 @ 41.29",
            "order 2 reduced to 250, keeps its place",
            "order 8 rests: 200 @ 41.25",
            "order 2 replaced: 600 @ 41.25, loses its place",
            "order 2 rests: 600 @ 41.25",
            "trade 4: 50 @ 41.29  buy #7 LARK  sell #9 NGPF",
            "trade 5: 150 @ 41.26  buy #4 LARK  sell #9 NGPF",
            "trade 6: 200 @ 41.25  buy #8 MERI  sell #9 NGPF",
            "trade 7: 300 @ 41.25  buy #2 TIDE  sell #9 NGPF",
            "order 10 killed: FOK for 300, only 200 available",
            "trade 8: 200 @ 41.30  buy #11 LARK  sell #3 NGPF",
            "order 11 remainder 100 cancelled (IOC)",
            "cancel 7 rejected: not in the order book",
            "order 12 rests: 400 @ 41.31");

    /** A sequencer clock that moves 1 to 400 µs between reads, from 09:00 UTC, the same way for the same seed. */
    static UtcClock clock(long seed) {
        Random r = new Random(seed);
        long[] t = {1_796_202_000_000_000_000L};    // 2026-12-02 09:00:00 UTC in ns
        return () -> t[0] += (1 + r.nextInt(400)) * 1_000L;
    }

    /** Seeded order flow: mostly day limit orders, some IOC and FOK, cancels and replaces of earlier orders. */
    static List<InboundMessage> randomFlow(long seed, int n, boolean limitOrdersOnly) {
        Random r = new Random(seed);
        String[] members = {"LARK", "MERI", "NGPF", "TIDE"};
        List<InboundMessage> msgs = new ArrayList<>();
        long orders = 0;
        for (int i = 0; i < n; i++) {
            double x = r.nextDouble();
            if (limitOrdersOnly || orders < 20 || x < 0.55) {
                TimeInForce tif = limitOrdersOnly ? DAY : x < 0.05 ? FOK : x < 0.12 ? IOC : DAY;
                msgs.add(new NewOrder(members[r.nextInt(4)], r.nextBoolean() ? BUY : SELL,
                        100L * (1 + r.nextInt(3)), 4120 + r.nextInt(16), tif));
                orders++;
            } else if (x < 0.85) {
                msgs.add(new Cancel(1 + r.nextLong(orders)));
            } else {
                msgs.add(new Replace(1 + r.nextLong(orders), 100L * (1 + r.nextInt(3)), 4120 + r.nextInt(16)));
            }
        }
        return msgs;
    }

    /** Sequences and matches {@code msgs} on one thread; returns every output, in order. */
    static List<Event> run(List<InboundMessage> msgs, long clockSeed) {
        MatchingEngine engine = new MatchingEngine();
        Sequencer sequencer = new Sequencer(3, clock(clockSeed), new ReplicatedLog(), engine);
        List<Event> out = new ArrayList<>();
        for (InboundMessage m : msgs) {
            sequencer.onInbound(m);
            out.addAll(engine.takeEvents());
        }
        return out;
    }

    static List<String> lines(List<Event> events) {
        return events.stream().map(Event::line).toList();
    }
}
