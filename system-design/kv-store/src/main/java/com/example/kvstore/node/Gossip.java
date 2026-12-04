package com.example.kvstore.node;

import com.example.kvstore.cluster.Heartbeat;
import com.example.kvstore.cluster.Membership;
import com.example.kvstore.model.NodeInfo;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** One gossip round: bump our heartbeat, swap heartbeat tables with one random node, merge its answer. */
public final class Gossip {

    private final NodeInfo self;
    private final Membership membership;
    private final Peers peers;
    private final Duration timeout;

    public Gossip(NodeInfo self, Membership membership, Peers peers, Duration timeout) {
        this.self = self;
        this.membership = membership;
        this.peers = peers;
        this.timeout = timeout;
    }

    public void round() {
        membership.beat();
        NodeInfo peer = membership.pickGossipPeer();
        Map<String, Heartbeat> mine = membership.heartbeats();
        try {
            membership.merge(peers.call(peer, api -> api.gossip(self.id(), mine)).get(timeout.toMillis(), TimeUnit.MILLISECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            // An unreachable peer is exactly what the failure detector will notice; nothing to do here.
        }
    }
}
