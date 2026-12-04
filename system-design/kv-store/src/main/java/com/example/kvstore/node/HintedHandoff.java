package com.example.kvstore.node;

import com.example.kvstore.cluster.Membership;
import com.example.kvstore.model.NodeInfo;
import com.example.kvstore.model.StoredRecord;
import com.example.kvstore.ring.Ring;
import com.example.kvstore.storage.HintStore;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Replays hints to their home replica once gossip says it is back, deleting each hint once it is delivered. */
public final class HintedHandoff {

    private final Ring ring;
    private final HintStore hints;
    private final Membership membership;
    private final Peers peers;
    private final Duration timeout;

    public HintedHandoff(Ring ring, HintStore hints, Membership membership, Peers peers, Duration timeout) {
        this.ring = ring;
        this.hints = hints;
        this.membership = membership;
        this.peers = peers;
        this.timeout = timeout;
    }

    /** @return hints delivered in this pass */
    public int replay() {
        int delivered = 0;
        for (NodeInfo target : ring.nodes()) {
            if (!membership.isAlive(target)) {
                continue;
            }
            for (Map.Entry<String, StoredRecord> hint : hints.pendingFor(target.id()).entrySet()) {
                try {
                    peers.call(target, api -> {
                        api.write(hint.getKey(), hint.getValue(), null);
                        return true;
                    }).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return delivered;
                } catch (Exception e) {
                    break;   // target not answering after all: keep its hints for the next pass
                }
                if (hints.removeIfUnchanged(target.id(), hint.getKey(), hint.getValue())) {
                    delivered++;
                }
            }
        }
        return delivered;
    }

    public Map<String, Integer> pending() {
        return hints.counts();
    }
}
