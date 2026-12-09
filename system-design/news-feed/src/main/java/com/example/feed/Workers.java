package com.example.feed;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Polls the outbox and the lanes every 200 ms. Tests switch this off and call the two steps by hand. */
@Component
@ConditionalOnProperty(name = "feed.workers", havingValue = "true")
class Workers {
    private final OutboxRelay relay;
    private final FanoutWorker worker;

    Workers(OutboxRelay relay, FanoutWorker worker) {
        this.relay = relay;
        this.worker = worker;
    }

    @Scheduled(fixedDelay = 200)
    void tick() {
        relay.runOnce();
        while (worker.runOnce()) {
            // drain all lanes, fresh first; an exception ends this tick and the task is retried next tick
        }
    }
}
