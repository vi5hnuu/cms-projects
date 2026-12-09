package com.example.exchange;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The leader's matching thread. It matches each input at once but holds the outputs until that input
 * is committed (on 2 of 3 nodes), stamps every output with its term, and never sleeps. The sequencer
 * hands inputs over through {@link #onMessage}, a lock-free queue (a ring buffer in a real engine).
 */
public final class EngineLoop implements Engine, Runnable {
    private final Queue<SequencedMessage> inbound = new ConcurrentLinkedQueue<>();
    private final Queue<Event> held = new ArrayDeque<>();      // touched only by the loop's thread
    private final MatchingEngine engine;
    private final ReplicatedLog log;
    private final Outputs outputs;
    private final Role role;
    private volatile boolean running = true;
    private volatile long lastApplied;

    /** {@code unsent}: outputs this engine already computed but readers haven't seen (a promoted standby's). */
    public EngineLoop(MatchingEngine engine, ReplicatedLog log, Outputs outputs, Role role, Collection<Event> unsent) {
        this.engine = engine;
        this.log = log;
        this.outputs = outputs;
        this.role = role;
        this.held.addAll(unsent);
    }

    @Override
    public void onMessage(SequencedMessage s) {                 // the sequencer's thread
        inbound.offer(s);
    }

    @Override
    public void run() {
        while (running) {
            SequencedMessage m = inbound.poll();             // never blocks
            if (m != null) engine.onMessage(m);              // match at once ...
            held.addAll(engine.takeEvents());                // ... but hold the outputs
            if (m != null) lastApplied = m.sequence();       // for monitoring and tests
            long committed = log.commitIndex();              // highest input on 2 of 3 nodes
            while (!held.isEmpty() && held.peek().inputSeq() <= committed)
                outputs.publish(held.poll(), role.term());   // readers drop older terms
            if (m == null) Thread.onSpinWait();              // spin: never sleep
        }
    }

    public void stop() {
        running = false;
    }

    /** The last input this loop has matched (its outputs may still be held). */
    public long lastApplied() {
        return lastApplied;
    }
}
