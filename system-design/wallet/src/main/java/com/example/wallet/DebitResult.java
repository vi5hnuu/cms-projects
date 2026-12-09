package com.example.wallet;

/** The sender partition's answer to a debit (and to an abort or cancel of the same transfer). */
public enum DebitResult {
    DEBITED(null),
    REJECTED_FUNDS("insufficient_funds"),
    KEY_REUSED("idempotency_key_reused"),
    /** Cancelled before any debit: the marker that refuses a late debit. */
    CANCELLED("cancelled"),
    /** Debited, then refunded because the receiver definitely refused. */
    REFUNDED("receiver_unavailable");

    private final String reason;

    DebitResult(String reason) {
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
