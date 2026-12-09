package com.example.mq;

import java.nio.ByteBuffer;
import java.time.Clock;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * One partition's replica on this broker, leader or follower. The leader tracks each follower from its fetches,
 * keeps the in-sync replica set (ISR), moves the high watermark and answers acks=all producers when it passes
 * their batch. A follower appends the leader's batches and learns the high watermark one fetch later.
 *
 * Leadership is fixed by configuration: this project has no controller quorum, no election and no leader
 * epochs beyond 0 (articles 222 and 324 cover those).
 */
public class Partition {
    private static final Logger LOG = LoggerFactory.getLogger(Partition.class);

    /** Who approves ISR changes. In Kafka the active controller writes them to the metadata log first. */
    interface Controller {
        void proposeIsr(Set<Integer> newIsr);
    }

    public record Status(int brokerId, String role, int leaderEpoch, long logEndOffset, long highWatermark,
                         List<Integer> isr, Map<Integer, Follower> followers, int waitingProduceRequests,
                         List<PartitionLog.SegmentInfo> segments) {}

    public record Follower(long logEndOffset, long msSinceCaughtUp) {}

    private final int brokerId;
    private final int leaderId;
    private final PartitionLog log;
    private final int minInsyncReplicas;
    private final long replicaLagTimeMaxMs;
    private final long produceTimeoutMs;
    private final Clock clock;
    private final int leaderEpoch = 0;
    private final Map<Integer, ReplicaState> replicas = new LinkedHashMap<>();   // followers, on the leader
    private final Purgatory purgatory = new Purgatory();
    private final Controller controller = this::applyIsr;  // stand-in: accepts every proposal at once
    private Set<Integer> isr;
    private volatile long highWatermark;

    public Partition(int brokerId, int leaderId, Collection<Integer> replicaIds, PartitionLog log,
                     int minInsyncReplicas, long replicaLagTimeMaxMs, long produceTimeoutMs, Clock clock) {
        this.brokerId = brokerId;
        this.leaderId = leaderId;
        this.log = log;
        this.minInsyncReplicas = minInsyncReplicas;
        this.replicaLagTimeMaxMs = replicaLagTimeMaxMs;
        this.produceTimeoutMs = produceTimeoutMs;
        this.clock = clock;
        this.isr = new TreeSet<>(replicaIds);
        for (int id : replicaIds) if (id != brokerId) replicas.put(id, new ReplicaState(clock.millis()));
    }

    public boolean isLeader() {
        return brokerId == leaderId;
    }

    // ---- leader: produce ----

    /** acks=all waits for the high watermark (and is refused up front below min ISR); acks=1 answers after the append. */
    public synchronized CompletableFuture<Long> produce(RecordBatch batch, boolean acksAll) {
        requireLeader();
        if (!batch.isValid()) throw new MqException(ErrorCode.CORRUPT_MESSAGE, "CRC mismatch");
        if (acksAll && isr.size() < minInsyncReplicas)
            throw new MqException(ErrorCode.NOT_ENOUGH_REPLICAS, "ISR " + isr + " is below min.insync.replicas " + minInsyncReplicas);
        long base = log.append(batch, leaderEpoch);          // a duplicate returns its original offset
        advanceHighWatermark();                             // an ISR of the leader alone commits at once (min ISR 1)
        notifyAll();                                        // wake long-polling followers
        if (!acksAll) return CompletableFuture.completedFuture(base);
        return purgatory.await(base + batch.recordCount(), base, highWatermark, produceTimeoutMs);
    }

    // ---- leader: replication ----

    /** A follower's fetch: validate, record what it has, then wait up to maxWaitMs for records it hasn't. */
    public void fetchForFollower(int replicaId, long fetchOffset, long maxWaitMs) throws InterruptedException {
        synchronized (this) {
            requireLeader();
            if (!replicas.containsKey(replicaId))
                throw new MqException(ErrorCode.INVALID_REQUEST, "broker " + replicaId + " is not a follower of this partition");
            if (fetchOffset > log.endOffset())
                throw new MqException(ErrorCode.OFFSET_OUT_OF_RANGE, "follower at " + fetchOffset + " is past the leader's log end " + log.endOffset());
            onFollowerFetch(replicaId, fetchOffset, clock.millis());
        }
        awaitData(fetchOffset, true, maxWaitMs);
    }

    synchronized void onFollowerFetch(int replicaId, long fetchOffset, long nowMs) {
        ReplicaState r = replicas.get(replicaId);
        r.logEndOffset = fetchOffset;                     // it has everything below fetchOffset
        if (fetchOffset >= log.endOffset()) r.lastCaughtUpMs = nowMs;
        else if (fetchOffset >= r.leoAtLastFetch) r.lastCaughtUpMs = r.lastFetchMs;   // had all there was last time
        r.leoAtLastFetch = log.endOffset();
        r.lastFetchMs = nowMs;
        if (!isr.contains(replicaId) && fetchOffset >= highWatermark)
            controller.proposeIsr(isrWith(replicaId));    // caught up to the HW: ask to rejoin the ISR
        advanceHighWatermark();
    }

    private void advanceHighWatermark() {
        if (isr.size() < minInsyncReplicas) return;       // too few copies: nothing new commits
        long hw = isr.stream().mapToLong(this::logEndOffsetOf).min().orElseThrow();
        if (hw > highWatermark) {
            highWatermark = hw;
            purgatory.completeUpTo(hw);                   // answer waiting acks=all producers
            notifyAll();                                  // wake long-polling consumers
        }
    }

    private long logEndOffsetOf(int id) {
        return id == brokerId ? log.endOffset() : replicas.get(id).logEndOffset;
    }

    @Scheduled(fixedDelay = 1000)
    void checkIsr() {
        maybeShrinkIsr(clock.millis());
    }

    /** Drop followers that haven't been caught up for replica.lag.time.max.ms. */
    public synchronized void maybeShrinkIsr(long nowMs) {
        if (!isLeader()) return;
        Set<Integer> keep = isr.stream()
                .filter(id -> id == brokerId || nowMs - replicas.get(id).lastCaughtUpMs <= replicaLagTimeMaxMs)
                .collect(Collectors.toCollection(TreeSet::new));
        if (keep.size() < isr.size()) controller.proposeIsr(keep);
    }

    private Set<Integer> isrWith(int replicaId) {
        Set<Integer> s = new TreeSet<>(isr);
        s.add(replicaId);
        return s;
    }

    private synchronized void applyIsr(Set<Integer> newIsr) {
        LOG.info("ISR {} -> {}", isr, newIsr);
        isr = new TreeSet<>(newIsr);
        advanceHighWatermark();                            // removing a laggard can move the high watermark
    }

    // ---- follower ----

    /** Appends batches fetched from the leader and takes the leader's high watermark, capped at its own log end. */
    public synchronized void appendFromLeader(ByteBuffer batches, long leaderHighWatermark) {
        if (isLeader()) throw new MqException(ErrorCode.NOT_LEADER_OR_FOLLOWER, "this broker leads the partition");
        for (RecordBatch b : RecordBatch.readAll(batches)) log.appendAsFollower(b);
        highWatermark = Math.max(highWatermark, Math.min(leaderHighWatermark, log.endOffset()));
    }

    // ---- reads ----

    /** Long poll: wait until there is something at or after offset below the limit (log end or high watermark). */
    public synchronized void awaitData(long offset, boolean upToLogEnd, long maxWaitMs) throws InterruptedException {
        long deadline = System.nanoTime() + maxWaitMs * 1_000_000;
        long remaining;
        while ((upToLogEnd ? log.endOffset() : highWatermark) <= offset
                && (remaining = (deadline - System.nanoTime()) / 1_000_000) > 0) {
            wait(remaining);
        }
    }

    public PartitionLog log() {
        return log;
    }

    public long highWatermark() {
        return highWatermark;
    }

    private void requireLeader() {
        if (!isLeader()) throw new MqException(ErrorCode.NOT_LEADER_OR_FOLLOWER, "broker " + leaderId + " leads this partition");
    }

    public synchronized Status status() {
        long now = clock.millis();
        Map<Integer, Follower> followers = new LinkedHashMap<>();
        replicas.forEach((id, r) -> followers.put(id, new Follower(r.logEndOffset, now - r.lastCaughtUpMs)));
        return new Status(brokerId, isLeader() ? "leader" : "follower", leaderEpoch, log.endOffset(), highWatermark,
                isLeader() ? List.copyOf(isr) : null, isLeader() ? followers : null, purgatory.size(), log.segments());
    }
}
