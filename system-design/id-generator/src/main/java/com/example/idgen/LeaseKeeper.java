package com.example.idgen;

import static com.example.idgen.IdLayout.EPOCH_MS;

import java.time.Clock;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Keeps this node's lease: claims a node number (only if the clock agrees with the store's),
 * renews it every 10 s, and stops the generator when the lease is lost or the clock drifts.
 * Lease 60 s, renew every 10 s, stop issuing 50 s after the last successful request was sent.
 */
@Component
public class LeaseKeeper {
    static final long USE_FOR_MS = 50_000;          // deadline = our clock at send + 50 s
    static final long START_MAX_OFFSET_MS = 500;    // refuse to claim further than this from the store
    static final long RENEW_MAX_OFFSET_MS = 1_000;  // drain if a renewal shows more than this

    private static final Logger log = LoggerFactory.getLogger(LeaseKeeper.class);

    private final LeaseStore store;
    private final IdGenerator generator;
    private final Clock clock;
    private final int region;
    private final String holder;

    public LeaseKeeper(LeaseStore store, IdGenerator generator, Clock clock,
                       @Value("${idgen.region}") int region, @Value("${HOSTNAME:local}") String holder) {
        this.store = store;
        this.generator = generator;
        this.clock = clock;
        this.region = region;
        this.holder = holder;
    }

    @Scheduled(fixedDelay = 10_000)
    public void tick() {
        try {
            Lease lease = generator.lease();
            if (lease == Lease.NONE) claim();
            else renew(lease);
        } catch (DataAccessException e) {
            // Ride through: the generator stops by itself when the confirmed deadline passes.
            log.warn("lease store unreachable: {}", e.getMessage());
        }
    }

    private void claim() {
        long t0 = clock.millis();
        long offset = store.nowMs() - (t0 + clock.millis()) / 2;
        if (Math.abs(offset) > START_MAX_OFFSET_MS) {
            log.error("clock is {} ms from the lease store's: not claiming a node number", -offset);
            return;
        }
        long sentAt = clock.millis(), sentNanos = System.nanoTime();
        Optional<LeaseStore.Claimed> c = store.claim(region, holder, sentAt - EPOCH_MS + USE_FOR_MS);
        if (c.isEmpty()) {
            log.error("no free node number in region {}", region);
            return;
        }
        LeaseStore.Claimed claimed = c.get();
        generator.start(new Lease(region, claimed.node(), claimed.generation(), claimed.notBeforeMs(),
                sentAt - EPOCH_MS + USE_FOR_MS, sentNanos + TimeUnit.MILLISECONDS.toNanos(USE_FOR_MS)));
        log.info("claimed region {} node {} generation {}, not before {} ms", region, claimed.node(),
                claimed.generation(), claimed.notBeforeMs());
    }

    private void renew(Lease lease) {
        long sentAt = clock.millis(), sentNanos = System.nanoTime();
        long deadline = sentAt - EPOCH_MS + USE_FOR_MS;
        Optional<Long> storeNow = store.renew(lease.region(), lease.node(), lease.generation(),
                generator.lastMs(), deadline);
        if (storeNow.isEmpty()) {
            log.error("lease on node {} generation {} lost; claiming a new number", lease.node(), lease.generation());
            generator.stop();
            claim();
            return;
        }
        long offset = storeNow.get() - (sentAt + clock.millis()) / 2;
        if (Math.abs(offset) > RENEW_MAX_OFFSET_MS) {
            log.error("clock is {} ms from the lease store's: draining", -offset);
            generator.stop();
            return;
        }
        generator.extend(deadline, sentNanos + TimeUnit.MILLISECONDS.toNanos(USE_FOR_MS));
    }
}
