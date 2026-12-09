package com.example.hotel;

import java.time.Duration;

/**
 * The external payment provider. Every call carries our idempotency key for the payment, so a retry
 * can't charge twice. It is outside our database: no transaction covers both (article 333).
 */
public interface PaymentProvider {
    /** Charges (or guarantees) the stay. Returns UNKNOWN if no answer arrives within {@code timeout}. */
    PaymentOutcome pay(String providerKey, long amountMinor, String paymentToken, Duration timeout);

    /** What happened to the payment with this key, as far as the provider knows now. */
    PaymentOutcome lookup(String providerKey);

    /**
     * Asks the provider to stop the payment. DECLINED means nothing was or will be taken; APPROVED means
     * it was too late, the money was taken.
     */
    PaymentOutcome cancel(String providerKey);
}
