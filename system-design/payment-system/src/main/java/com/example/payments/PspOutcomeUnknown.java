package com.example.payments;

/**
 * A 5xx, a timeout or a reset connection: the PSP may or may not have acted (article 344).
 * Never treated as a failure; the caller retries with the same key or asks the PSP.
 */
public class PspOutcomeUnknown extends RuntimeException {
    public PspOutcomeUnknown(String message, Throwable cause) {
        super(message, cause);
    }
}
