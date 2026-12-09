package com.example.hotel;

import java.time.Clock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Gives back the rooms of holds nobody paid for. Only status held expires; confirming never does. */
@Component
public class HoldExpiryJob {
    static final int BATCH = 100;

    private final Reservations reservations;
    private final Clock clock;

    public HoldExpiryJob(Reservations reservations, Clock clock) {
        this.reservations = reservations;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 5_000)
    public void run() {
        while (reservations.releaseExpired(clock.instant(), BATCH) == BATCH) {
            // a full batch: there may be more
        }
    }
}
