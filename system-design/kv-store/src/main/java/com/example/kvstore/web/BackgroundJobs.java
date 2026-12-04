package com.example.kvstore.web;

import com.example.kvstore.node.KvNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The node's timers: gossip, hint replay, Merkle repair, periodic log sync and compaction. */
@Component
@ConditionalOnProperty(name = "kv.background-jobs", havingValue = "true", matchIfMissing = true)
class BackgroundJobs {

    private final KvNode node;

    BackgroundJobs(KvNode node) {
        this.node = node;
    }

    @Scheduled(fixedDelayString = "${kv.gossip-interval-ms}")
    void gossip() {
        node.gossip().round();
    }

    @Scheduled(fixedDelayString = "${kv.hint-replay-interval-ms}")
    void replayHints() {
        node.handoff().replay();
    }

    @Scheduled(fixedDelayString = "${kv.repair-interval-ms}", initialDelayString = "${kv.repair-interval-ms}")
    void repair() {
        node.repairNext();
    }

    @Scheduled(fixedDelayString = "${kv.sync-interval-ms}")
    void sync() {
        node.sync();
    }

    @Scheduled(fixedDelayString = "${kv.compaction-interval-ms}", initialDelayString = "${kv.compaction-interval-ms}")
    void compact() {
        node.compact();
    }
}
