package com.example.exchange.feed;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.exchange.InboundMessage;
import com.example.exchange.MatchingEngine;
import com.example.exchange.ReplicatedLog;
import com.example.exchange.Sequencer;
import com.example.exchange.Side;
import com.example.exchange.TimeInForce;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Article 350, deep dive 2: arbitration between two lines, retransmission for small gaps, snapshots for big ones. */
class FeedHandlerTest {
    /** The exchange side: an engine whose outputs become feed packets, one per input. */
    private final MatchingEngine engine = new MatchingEngine();
    private final Sequencer sequencer = new Sequencer(3, () -> 0L, new ReplicatedLog(), engine);
    private final FeedPublisher publisher = new FeedPublisher();
    /** Retransmission answers arrive later, not inside the request. */
    private final Queue<FeedPacket> resent = new ArrayDeque<>();
    private final FeedHandler handler = new FeedHandler((from, to) -> resent.add(publisher.resend(from, to)), publisher::snapshot);

    private FeedPacket publish(InboundMessage m) {
        sequencer.onInbound(m);
        return publisher.publish(engine.takeEvents());
    }

    private FeedPacket add(long price) {
        return publish(new InboundMessage.NewOrder("TIDE", Side.SELL, 100, price, TimeInForce.DAY));
    }

    private void deliverResent() {
        while (!resent.isEmpty()) handler.onPacket(resent.poll());
    }

    @Test
    void aGapOnBothLinesWaitsForRetransmissionAndIsNeverAppliedOutOfOrder() {
        FeedPacket p1 = add(4130), p2 = add(4131), p3 = add(4132);
        FeedPacket p4 = publish(new InboundMessage.Cancel(3));   // refers to the order added by the lost packet
        handler.onPacket(p1);
        handler.onPacket(p1);                                      // line B's copy: dropped
        handler.onPacket(p2);
        handler.onPacket(p4);                                      // 3 lost on both lines
        assertThat(handler.expected()).isEqualTo(3);
        assertThat(handler.buffered()).isEqualTo(1);               // 4 waits; applying it now would fail
        assertThat(handler.requests()).isEqualTo(1);
        assertThat(resent).singleElement().satisfies(p -> assertThat(p.firstSequence()).isEqualTo(3));

        deliverResent();
        assertThat(handler.expected()).isEqualTo(5);
        assertThat(handler.book().orders()).isEqualTo(publisher.book().orders());
        assertThat(handler.book().size()).isEqualTo(2);
    }

    @Test
    void aHeartbeatRevealsALostLastPacket() {
        handler.onPacket(add(4130));
        add(4131);                                                 // the last packet of a burst, lost on both lines
        handler.onPacket(publisher.heartbeat());
        assertThat(handler.requests()).isEqualTo(1);
        deliverResent();
        assertThat(handler.book().orders()).isEqualTo(publisher.book().orders());
    }

    @Test
    void twoLossyLinesABurstAndAStallStillGiveTheExchangesBook() {
        Random r = new Random(350);
        List<InboundMessage> flow = flow(r, 20_000);
        int bothLost = 0, stalled = 0;
        for (int k = 0; k < flow.size(); k++) {
            FeedPacket p = publish(flow.get(k));
            // Each line drops 1% of packets; line A loses 400 in a row (a switch failover), line B a burst inside it.
            boolean a = r.nextDouble() >= 0.01 && !(k >= 8_000 && k < 8_400);
            boolean b = r.nextDouble() >= 0.01 && !(k >= 8_300 && k < 8_350);
            if (k >= 14_000 && stalled < 900) {                   // the handler stalls and misses 900 messages
                stalled += p.messages().size();
                continue;
            }
            if (!a && !b) bothLost++;
            if (a) handler.onPacket(p);
            if (b) handler.onPacket(p);
            deliverResent();                                       // answers arrive a little later
        }

        assertThat(bothLost).isGreaterThan(50);
        assertThat(handler.requests()).isPositive();               // small double losses: asked for
        assertThat(handler.recoveries()).isEqualTo(1);             // the 900-message stall: a snapshot
        assertThat(handler.expected()).isEqualTo(publisher.heartbeat().firstSequence());
        assertThat(handler.buffered()).isZero();
        assertThat(handler.book().size()).isPositive();
        assertThat(handler.book().orders()).isEqualTo(publisher.book().orders());
    }

    /** Busy order flow around 41.20-41.45 with plenty of cancels, so the book changes all the time. */
    private List<InboundMessage> flow(Random r, int n) {
        List<InboundMessage> msgs = new ArrayList<>();
        long orders = 0;
        for (int k = 0; k < n; k++) {
            if (orders < 50 || r.nextDouble() < 0.5) {
                Side side = r.nextBoolean() ? Side.BUY : Side.SELL;
                long px = side == Side.BUY ? 4120 + r.nextInt(18) : 4128 + r.nextInt(18);
                msgs.add(new InboundMessage.NewOrder("LARK", side, 100L * (1 + r.nextInt(5)), px, TimeInForce.DAY));
                orders++;
            } else {
                msgs.add(new InboundMessage.Cancel(1 + r.nextLong(orders)));
            }
        }
        return msgs;
    }
}
