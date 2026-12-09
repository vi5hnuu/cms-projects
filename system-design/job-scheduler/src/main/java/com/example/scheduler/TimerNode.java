package com.example.scheduler;

import jakarta.annotation.PreDestroy;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * One timer node: takes free shard leases, renews them every 3 s, and fires its shards every 200 ms.
 * It stops firing a shard on its own if it hasn't renewed for 7 s, measured on its monotonic clock from before the
 * renew request: 3 s before the database lets anyone else take the 10 s lease.
 */
@Component
public class TimerNode {
    private static final Logger log = LoggerFactory.getLogger(TimerNode.class);
    static final long RENEW_EVERY = TimeUnit.SECONDS.toNanos(3);
    static final long STOP_AFTER = TimeUnit.SECONDS.toNanos(7);

    private record Held(long token, long renewedAt) {}

    private final String owner = "timer-" + UUID.randomUUID().toString().substring(0, 8);
    private final Map<Integer, Held> held = new ConcurrentHashMap<>();
    private final ShardLeases leases;
    private final FireStep fireStep;

    public TimerNode(ShardLeases leases, FireStep fireStep) {
        this.leases = leases;
        this.fireStep = fireStep;
    }

    @Scheduled(fixedDelay = 200)
    public void tick() {
        for (int shard = 0; shard < Schedules.SHARDS; shard++) {
            try {
                tick(shard);
            } catch (DataAccessException e) {
                log.warn("shard {}: {}", shard, e.getMessage());
            }
        }
    }

    private void tick(int shard) {
        long sent = System.nanoTime();                        // measure from before the request
        Held h = held.get(shard);
        if (h == null) {
            var token = leases.tryAcquire(shard, owner);
            if (token.isEmpty()) {
                return;
            }
            h = new Held(token.getAsLong(), sent);
            log.info("{} owns shard {} with token {}", owner, shard, h.token());
        } else if (sent - h.renewedAt() >= RENEW_EVERY && leases.renew(shard, h.token())) {
            h = new Held(h.token(), sent);
        }
        if (System.nanoTime() - h.renewedAt() > STOP_AFTER) {
            held.remove(shard);                               // can't prove we still own it: stop firing
            return;
        }
        held.put(shard, h);
        try {
            var fired = fireStep.fire(shard, h.token());
            if (!fired.isEmpty()) {
                log.info("shard {} fired {}", shard, fired);
            }
        } catch (StaleLeaseException e) {
            held.remove(shard);
            log.info("{}: {}", owner, e.getMessage());
        }
    }

    @PreDestroy
    void releaseAll() {
        held.forEach((shard, h) -> leases.release(shard, h.token()));
    }
}
