package com.example.exchange;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * One partition with one book (VLQR), run the simple way: the caller's thread sequences the message,
 * logs it and matches it, one message at a time (the monitor stands in for "one thread"). The replicated,
 * busy-spinning leader loop and the failover are exercised by the tests, not by this demo app.
 */
@Component
public class Exchange {
    private final ReplicatedLog inputLog = new ReplicatedLog();
    private final MatchingEngine engine = new MatchingEngine();
    private final Sequencer sequencer = new Sequencer(3, UtcClock.system(), inputLog, engine);
    private final List<Event> outputLog = new ArrayList<>();

    public record Result(long inputSeq, List<Event> events) {}

    public record Replay(long inputs, long outputs, String liveHash, String replayHash, boolean identical) {}

    public synchronized Result submit(InboundMessage msg) {
        sequencer.onInbound(msg);
        List<Event> events = engine.takeEvents();
        outputLog.addAll(events);
        return new Result(sequencer.lastSequence(), events);
    }

    /** Replays the whole input log through a fresh engine and compares its outputs with the ones sent. */
    public synchronized Replay replay() {
        MatchingEngine fresh = new MatchingEngine();
        List<SequencedMessage> log = inputLog.committed(ReplicatedLog.B);
        List<Event> replayed = new ArrayList<>();
        for (SequencedMessage m : log) {
            fresh.onMessage(m);
            replayed.addAll(fresh.takeEvents());
        }
        String live = EventHash.of(outputLog), again = EventHash.of(replayed);
        return new Replay(log.size(), replayed.size(), live, again, replayed.equals(outputLog));
    }

    public synchronized List<OrderBook.Level> levels(Side side) {
        return engine.book().levels(side);
    }
}
