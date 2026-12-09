package com.example.idgen;

import static com.example.idgen.IdLayout.EPOCH_MS;

import java.time.Clock;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/** Part of the readiness check: DOWN while this node can't issue, so clients send requests elsewhere. */
@Component("idNode")
public class IdNodeHealth implements HealthIndicator {
    private final IdGenerator generator;
    private final Clock clock;

    public IdNodeHealth(IdGenerator generator, Clock clock) {
        this.generator = generator;
        this.clock = clock;
    }

    @Override
    public Health health() {
        Lease lease = generator.lease();
        long now = clock.millis() - EPOCH_MS;
        if (now > lease.deadlineMs()) return Health.down().withDetail("reason", "no-lease").build();
        if (generator.lastMs() - now > IdGenerator.MAX_BACKWARD_WAIT_MS) {
            return Health.down().withDetail("reason", "clock-behind").build();
        }
        return Health.up().withDetail("region", lease.region()).withDetail("node", lease.node())
                .withDetail("generation", lease.generation()).build();
    }
}
