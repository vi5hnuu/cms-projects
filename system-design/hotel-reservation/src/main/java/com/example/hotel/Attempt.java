package com.example.hotel;

import java.time.Instant;

/**
 * One confirm request: a payment attempt row. {@code repeat} is true when the confirm key was seen
 * before; the stored state then answers the client without calling the provider again.
 */
public record Attempt(long attemptId, String reservationId, String providerKey, long amount, String currency,
                      String state, Instant deadline, String confirmationCode, boolean repeat) {
    public boolean isRepeat() {
        return repeat;
    }
}
