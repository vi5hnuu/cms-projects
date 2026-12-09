package com.example.wallet;

/** The receiver partition's answer to a credit; the same answer every time for one transfer ID. */
public enum CreditResult {
    CREDITED,
    /** The receiving wallet doesn't exist: a definite "no", safe to refund. */
    REFUSED
}
