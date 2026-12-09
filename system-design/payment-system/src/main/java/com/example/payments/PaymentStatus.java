package com.example.payments;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * The payment state machine (article 344). Each status lists the statuses it may be reached from;
 * {@link Payments#transition} turns that into a compare-and-set.
 */
public enum PaymentStatus {
    CREATED,                   // our row exists, the PSP doesn't know the payment yet
    REQUIRES_PAYMENT_METHOD,   // registered at the PSP, waiting for a card (or the last one was declined)
    REQUIRES_ACTION,           // 3-D Secure
    PROCESSING,                // submitted: the outcome isn't known yet
    SUCCEEDED,                 // money captured (final)
    CANCELED;                  // no money taken (final)

    /** The statuses a PSP event may move a payment from. Final statuses are never left. */
    public Set<PaymentStatus> allowedFrom() {
        return switch (this) {
            // a decline or failed 3-D Secure sends the buyer back for another card
            // (from CREATED only by registering at the PSP: Payments.registered)
            case REQUIRES_PAYMENT_METHOD -> EnumSet.of(REQUIRES_ACTION, PROCESSING);
            case REQUIRES_ACTION -> EnumSet.of(REQUIRES_PAYMENT_METHOD);
            case PROCESSING -> EnumSet.of(REQUIRES_PAYMENT_METHOD, REQUIRES_ACTION);
            // the PSP captured the money: accepted from every open state, whatever we missed in between
            case SUCCEEDED -> EnumSet.of(CREATED, REQUIRES_PAYMENT_METHOD, REQUIRES_ACTION, PROCESSING);
            case CANCELED -> EnumSet.of(CREATED, REQUIRES_PAYMENT_METHOD, REQUIRES_ACTION);
            case CREATED -> EnumSet.noneOf(PaymentStatus.class);
        };
    }

    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static PaymentStatus fromWire(String s) {
        return valueOf(s.toUpperCase(Locale.ROOT));
    }
}
