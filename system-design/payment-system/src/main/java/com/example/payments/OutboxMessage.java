package com.example.payments;

/** A message for other services, written to the outbox in the transaction that caused it. */
public record OutboxMessage(String topic, String key, String payload) {
}
