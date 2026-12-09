package com.example.exchange;

/**
 * One partition's sequencer: a single thread with a counter. Each accepted message gets the next
 * sequence number (no gaps), a UTC time stamp, a place in the input log, and then goes to the engine.
 * Not thread-safe on purpose: exactly one thread calls {@link #onInbound}.
 */
public final class Sequencer {
    private final int partition;
    private final UtcClock clock;
    private final ReplicatedLog inputLog;
    private final Engine engine;
    private long lastSequence;

    /** Continues after whatever the log already holds (0 for a new day, more after a failover). */
    public Sequencer(int partition, UtcClock clock, ReplicatedLog inputLog, Engine engine) {
        this.partition = partition;
        this.clock = clock;
        this.inputLog = inputLog;
        this.engine = engine;
        this.lastSequence = inputLog.lastSequence();
    }

    public void onInbound(InboundMessage msg) {
        long seq = ++lastSequence;                                   // one thread: no gaps, no locks
        SequencedMessage s = msg.sequenced(partition, seq, clock.utcNanos());
        inputLog.append(s);                                          // the source of truth
        engine.onMessage(s);                                         // the engine never reads a clock
    }

    public long lastSequence() {
        return lastSequence;
    }
}
