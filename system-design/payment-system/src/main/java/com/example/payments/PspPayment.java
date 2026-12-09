package com.example.payments;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

/**
 * A payment as the PSP describes it. {@code reference} is our payment ID, attached as metadata
 * when we created it, so every PSP object can be traced back to ours.
 */
public record PspPayment(String id, String reference, String status, long amount, String currency, Long fee,
                         @JsonProperty("client_secret") String clientSecret,
                         @JsonProperty("captured_at") Instant capturedAt) {
}
