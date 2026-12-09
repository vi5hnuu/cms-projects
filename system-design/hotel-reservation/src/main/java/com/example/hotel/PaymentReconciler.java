package com.example.hotel;

import com.example.hotel.PaymentOutcome.Status;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Turns "we don't know" into a known outcome. Every 30 s it asks the provider about attempts still unsettled
 * after 30 s and settles them with the same compare-and-set transitions as confirm. At an attempt's deadline
 * it cancels the payment at the provider first: only when the provider says nothing was taken do the rooms
 * go back; if the money was taken after all, the reservation is confirmed (forward recovery).
 */
@Component
public class PaymentReconciler {
    static final Duration MIN_AGE = Duration.ofSeconds(30);
    private static final Logger log = LoggerFactory.getLogger(PaymentReconciler.class);

    private final PaymentAttempts attempts;
    private final PaymentProvider provider;
    private final ConfirmService confirm;
    private final Reservations reservations;
    private final Clock clock;

    public PaymentReconciler(PaymentAttempts attempts, PaymentProvider provider, ConfirmService confirm,
                             Reservations reservations, Clock clock) {
        this.attempts = attempts;
        this.provider = provider;
        this.confirm = confirm;
        this.reservations = reservations;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 30_000)
    public void run() {
        Instant now = clock.instant();
        for (Attempt a : attempts.unsettled(now.minus(MIN_AGE), 100)) {
            if (now.isBefore(a.deadline())) {
                confirm.settle(a, provider.lookup(a.providerKey()));
                continue;
            }
            PaymentOutcome cancelled = provider.cancel(a.providerKey());
            if (cancelled.status() == Status.DECLINED) reservations.releaseAbandoned(a);   // nothing taken
            else if (cancelled.status() == Status.APPROVED) confirm.settle(a, cancelled);  // taken: confirm
            else log.warn("Payment {} past its deadline and still unresolved", a.providerKey());   // alert
        }
    }
}
