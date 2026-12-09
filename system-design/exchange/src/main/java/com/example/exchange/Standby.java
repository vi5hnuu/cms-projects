package com.example.exchange;

import java.util.ArrayList;
import java.util.List;

/**
 * The hot standby: the same engine applying the same committed inputs, with its outputs suppressed.
 * On failover it may take over only if it agrees with every output readers already saw; it then
 * publishes from the readers' next output sequence number under a new term.
 */
public final class Standby {
    private final MatchingEngine engine = new MatchingEngine();
    private final List<Event> computed = new ArrayList<>();
    private long applied;

    public void apply(List<SequencedMessage> committed) {
        for (SequencedMessage m : committed) {
            if (m.sequence() <= applied) continue;
            engine.onMessage(m);
            computed.addAll(engine.takeEvents());
            applied = m.sequence();
        }
    }

    public boolean agreesWith(List<Event> sent) {
        return sent.size() <= computed.size() && EventHash.of(computed.subList(0, sent.size())).equals(EventHash.of(sent));
    }

    /** Becomes the leader of {@code term}, or refuses if it would contradict what readers were told. */
    public EngineLoop promote(ReplicatedLog log, Outputs outputs, long term, List<Event> readersSaw) {
        if (!agreesWith(readersSaw)) {
            throw new IllegalStateException("standby disagrees with the outputs already sent: not promoted");
        }
        List<Event> unsent = computed.subList(readersSaw.size(), computed.size());
        return new EngineLoop(engine, log, outputs, new Role(term), List.copyOf(unsent));
    }
}
