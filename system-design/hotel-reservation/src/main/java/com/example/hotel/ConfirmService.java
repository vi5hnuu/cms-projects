package com.example.hotel;

import java.time.Duration;
import org.springframework.stereotype.Service;

/**
 * :confirm as a small saga (article 333): the hold is compensatable, the payment is the pivot, recording
 * confirmed is retriable. The provider call happens outside any transaction, and nothing here gives rooms
 * back while money might still be taken.
 */
@Service
public class ConfirmService {
    /** Inside the 5-second answer of article 331; after it, the guest gets 202 and polls. */
    public static final Duration PROVIDER_TIMEOUT = Duration.ofSeconds(4);

    private final PaymentAttempts attempts;
    private final PaymentProvider provider;
    private final Reservations reservations;

    public ConfirmService(PaymentAttempts attempts, PaymentProvider provider, Reservations reservations) {
        this.attempts = attempts;
        this.provider = provider;
        this.reservations = reservations;
    }

    public ConfirmResult confirm(String scope, String key, String reservationId, String paymentToken) {
        Attempt a = attempts.begin(scope, key, reservationId);   // txn: held -> confirming, attempt 'sent'
        if (a.isRepeat()) return ConfirmResult.of(a);             // same key: stored answer or 409 in progress
        PaymentOutcome out = provider.pay(a.providerKey(), a.amount(), paymentToken, PROVIDER_TIMEOUT);
        return settle(a, out);
    }

    ConfirmResult settle(Attempt a, PaymentOutcome out) {         // also called by the reconciler
        return switch (out.status()) {
            case APPROVED -> reservations.markConfirmed(a, out);  // CAS confirming -> confirmed + outbox
            case DECLINED -> reservations.backToHeld(a, out);     // CAS confirming -> held, 402
            case PENDING, UNKNOWN -> ConfirmResult.stillConfirming(a);   // 202
        };
    }
}
