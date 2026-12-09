package com.example.notify;

import java.time.Clock;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** A channel worker's loop (article 293, deep dive 3): claim, re-check, render, pace, send, record. */
@Component
public class DeliveryWorker {
    private final Deliveries deliveries;
    private final Clock clock;
    private final Settings settings;
    private final Templates templates;
    private final Limiters limiters;
    private final Providers providers;

    DeliveryWorker(Deliveries deliveries, Clock clock, Settings settings, Templates templates,
                   Limiters limiters, Providers providers) {
        this.deliveries = deliveries;
        this.clock = clock;
        this.settings = settings;
        this.templates = templates;
        this.limiters = limiters;
        this.providers = providers;
    }

    void handle(DeliveryTask task) {
        Optional<Delivery> claimed = deliveries.claim(task.deliveryId());   // conditional UPDATE above
        if (claimed.isEmpty()) return;                                     // duplicate task: already handled
        Delivery d = claimed.get();
        if (clock.instant().isAfter(d.expiresAt())) { deliveries.markExpired(d); return; }
        if (!settings.stillAllowed(d)) { deliveries.markSuppressed(d); return; }
        Rendered msg = templates.render(d);                     // locale, channel limits (article 294)
        limiters.forProvider(d.provider()).acquire();           // stay under the provider's quota
        SendResult r = providers.get(d.provider()).send(d, msg);
        deliveries.record(d, r);                                // sent | retry later | failed for good
    }
}
