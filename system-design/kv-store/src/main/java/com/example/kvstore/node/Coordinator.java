package com.example.kvstore.node;

import com.example.kvstore.cluster.Membership;
import com.example.kvstore.cluster.Target;
import com.example.kvstore.model.Dot;
import com.example.kvstore.model.NodeInfo;
import com.example.kvstore.model.Sibling;
import com.example.kvstore.model.StoredRecord;
import com.example.kvstore.model.VersionVector;
import com.example.kvstore.ring.Ring;
import com.example.kvstore.storage.ReplicaStore;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * The request layer: any node can coordinate any get or put. It finds the key's home replicas on the ring,
 * sends to all of them (or to fallbacks with hints), waits for the fastest W or R, and reconciles reads.
 */
public final class Coordinator {

    private final NodeInfo self;
    private final Ring ring;
    private final int n;
    private final Membership membership;
    private final Peers peers;
    private final ReplicaStore store;
    private final Clock clock;
    private final Duration writeTimeout;
    private final Duration readTimeout;
    private final Pattern vvKeys;
    private final AtomicLong lastTimestamp = new AtomicLong();

    public Coordinator(NodeInfo self, Ring ring, int n, Membership membership, Peers peers, ReplicaStore store,
                       Clock clock, Duration writeTimeout, Duration readTimeout, Pattern vvKeys) {
        this.self = self;
        this.ring = ring;
        this.n = n;
        this.membership = membership;
        this.peers = peers;
        this.store = store;
        this.clock = clock;
        this.writeTimeout = writeTimeout;
        this.readTimeout = readTimeout;
        this.vvKeys = vvKeys;
    }

    public ConflictMode modeFor(String key) {
        return vvKeys.matcher(key).matches() ? ConflictMode.VV : ConflictMode.LWW;
    }

    // ---------------------------------------------------------------- write path

    public PutResult put(PutCommand cmd) {
        List<NodeInfo> home = ring.preferenceList(cmd.key(), n);              // one home replica per zone
        if (modeFor(cmd.key()) == ConflictMode.VV && !home.contains(self)) {  // only a home replica may mint a dot
            return forward(home, cmd);
        }
        List<Target> targets = membership.healthyTargets(cmd.key(), home);   // down home replica -> fallback + hint
        if (targets.size() < cmd.w()) {
            throw new Unavailable("only " + targets.size() + " live nodes for W=" + cmd.w());
        }
        StoredRecord version = newVersion(cmd);                               // timestamp, or a dot + context
        List<CompletableFuture<Boolean>> calls = targets.stream()
                .map(t -> sendWrite(t.node(), cmd.key(), version, t.hintFor())).toList();
        List<Boolean> acks = Quorum.firstN(calls, cmd.w(), writeTimeout);     // wait for the fastest W of N
        if (acks.size() < cmd.w()) {
            throw new WriteTimeout(cmd.key(), acks.size(), cmd.w());          // outcome unknown
        }
        return new PutResult(self.id(), describe(targets), acks.size(), version.context().encode());
    }

    /**
     * Builds the version to replicate. Last write wins: one sibling with a timestamp. Version vectors: under a
     * lock, mint the next dot of this node, drop the local siblings the client's context has seen (the write
     * replaces them), keep the rest (concurrent: they become siblings), and store the result locally before
     * the lock is released, so two concurrent writes here never mint the same dot.
     */
    private StoredRecord newVersion(PutCommand cmd) {
        long now = clock.millis();
        long expiresAt = cmd.ttlSeconds() == null ? 0 : now + cmd.ttlSeconds() * 1000;
        if (modeFor(cmd.key()) == ConflictMode.LWW) {
            // Without a client timestamp, use this node's clock, made strictly increasing so two writes
            // coordinated here in the same millisecond still have an order.
            long ts = cmd.timestamp() != null ? cmd.timestamp() : lastTimestamp.updateAndGet(prev -> Math.max(now, prev + 1));
            return new StoredRecord(List.of(new Sibling(cmd.value(), null, ts, self.id(), now, expiresAt)), VersionVector.EMPTY);
        }
        VersionVector seen = VersionVector.decode(cmd.context());
        synchronized (store) {
            StoredRecord local = store.get(cmd.key());
            VersionVector localCtx = local == null ? VersionVector.EMPTY : local.context();
            Dot dot = new Dot(self.id(), localCtx.get(self.id()) + 1);
            List<Sibling> kept = new ArrayList<>();
            if (local != null) {
                local.siblings().stream().filter(s -> !seen.covers(s.dot())).forEach(kept::add);
            }
            kept.add(new Sibling(cmd.value(), dot, now, self.id(), now, expiresAt));
            StoredRecord version = new StoredRecord(kept, localCtx.merge(seen).with(dot));
            store.apply(cmd.key(), version);
            return version;
        }
    }

    private CompletableFuture<Boolean> sendWrite(NodeInfo node, String key, StoredRecord version, String hintFor) {
        return peers.call(node, api -> {
            api.write(key, version, hintFor);
            return Boolean.TRUE;
        });
    }

    /** Version-vector write arriving at a non-home node: hand it to a live home replica, own zone first. */
    private PutResult forward(List<NodeInfo> home, PutCommand cmd) {
        NodeInfo to = home.stream().filter(membership::isAlive)
                .min(Comparator.comparing((NodeInfo h) -> !h.zone().equals(self.zone())))
                .orElseThrow(() -> new Unavailable("no live home replica to coordinate " + cmd.key()));
        try {
            return peers.call(to, api -> api.coordinatePut(cmd)).get(2 * writeTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (cause instanceof Unavailable u) {
                throw u;
            }
            throw new WriteTimeout(cmd.key(), 0, cmd.w());
        }
    }

    private static List<String> describe(List<Target> targets) {
        return targets.stream().map(t -> t.hintFor() == null ? t.node().id() : t.node().id() + " (hint for " + t.hintFor() + ")").toList();
    }

    // ---------------------------------------------------------------- read path

    /**
     * Reads from R live home replicas: a full read from the first (this node if it is one) and digests from
     * the others. Matching digests answer at once. A mismatch fetches the full copies, merges them, writes the
     * merged record back to the stale replicas (blocking read repair) and only then answers.
     */
    public ReadResult get(String key, int r) {
        List<NodeInfo> replicas = new ArrayList<>(ring.preferenceList(key, n).stream().filter(membership::isAlive).toList());
        replicas.sort(Comparator.comparing((NodeInfo h) -> !h.equals(self)));
        if (replicas.size() < r) {
            throw new Unavailable("only " + replicas.size() + " live home replicas for R=" + r);
        }
        List<NodeInfo> asked = replicas.subList(0, r);
        CompletableFuture<StoredRecord> full = peers.call(asked.getFirst(), api -> api.read(key));
        Map<NodeInfo, CompletableFuture<Long>> digests = new LinkedHashMap<>();
        for (NodeInfo node : asked.subList(1, r)) {
            digests.put(node, peers.call(node, api -> api.digest(key)));
        }
        StoredRecord data = await(full, key);
        long expected = StoredRecord.digest(data);
        boolean match = true;
        for (CompletableFuture<Long> d : digests.values()) {
            match &= await(d, key) == expected;
        }
        if (match) {
            return result(data, asked, List.of());
        }
        Map<NodeInfo, StoredRecord> copies = new LinkedHashMap<>();
        copies.put(asked.getFirst(), data);
        for (NodeInfo node : digests.keySet()) {
            copies.put(node, await(peers.call(node, api -> api.read(key)), key));
        }
        StoredRecord merged = copies.values().stream().reduce(null, StoredRecord::merge);
        long mergedDigest = StoredRecord.digest(merged);
        List<NodeInfo> stale = copies.entrySet().stream()
                .filter(e -> StoredRecord.digest(e.getValue()) != mergedDigest).map(Map.Entry::getKey).toList();
        List<CompletableFuture<Boolean>> repairs = stale.stream().map(node -> sendWrite(node, key, merged, null)).toList();
        Quorum.firstN(repairs, repairs.size(), writeTimeout);
        return result(merged, asked, stale);
    }

    private ReadResult result(StoredRecord rec, List<NodeInfo> asked, List<NodeInfo> repaired) {
        List<String> values = rec == null ? List.of() : rec.liveValues(clock.millis());
        String context = rec == null ? "" : rec.context().encode();
        return new ReadResult(self.id(), values, context, asked.stream().map(NodeInfo::id).toList(),
                repaired.stream().map(NodeInfo::id).toList());
    }

    private <T> T await(CompletableFuture<T> call, String key) {
        try {
            return call.get(readTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ReadTimeout("interrupted reading " + key);
        } catch (Exception e) {
            throw new ReadTimeout("a replica did not answer the read of " + key + " in time");
        }
    }
}
