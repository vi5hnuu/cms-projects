package com.example.mq;

/** What the leader knows about one follower, learned only from that follower's fetch requests. */
class ReplicaState {
    long logEndOffset;        // the follower has every offset below this
    long lastCaughtUpMs;      // last time it had everything the leader had (at that fetch or the one before)
    long leoAtLastFetch;      // the leader's log end when the follower last fetched
    long lastFetchMs;

    ReplicaState(long nowMs) {
        lastCaughtUpMs = nowMs;
        lastFetchMs = nowMs;
    }
}
