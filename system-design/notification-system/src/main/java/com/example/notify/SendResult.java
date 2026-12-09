package com.example.notify;

import java.time.Duration;

/** Every provider answer, classified into the six outcomes of article 294, deep dive 6. */
public sealed interface SendResult {
    /** Accepted by the provider: not yet seen by the person. */
    record Sent(String providerMessageId) implements SendResult {}
    /** 5xx, 429 (with Retry-After), connection refused. */
    record RetryLater(Duration after) implements SendResult {}
    /** Timeout or crash: did the provider take it? Nobody knows yet. */
    record NoAnswer() implements SendResult {}
    /** 410 Unregistered, hard bounce, invalid number. */
    record ContactDead(String reason) implements SendResult {}
    /** The recipient replied STOP; the provider blocks the number. */
    record OptedOut() implements SendResult {}
    /** 400 Bad Request and friends: our bug, fails the same way on every retry. */
    record Rejected(String reason) implements SendResult {}
}
