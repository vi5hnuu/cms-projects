package com.example.wallet;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * A fact, written to the partition's log before anything else happens. Every event carries the
 * time {@code decide} stamped on it, so replay never reads a clock.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = Event.Opened.class, name = "Opened"),
        @JsonSubTypes.Type(value = Event.ToppedUp.class, name = "ToppedUp"),
        @JsonSubTypes.Type(value = Event.Debited.class, name = "Debited"),
        @JsonSubTypes.Type(value = Event.DebitRejected.class, name = "DebitRejected"),
        @JsonSubTypes.Type(value = Event.Credited.class, name = "Credited"),
        @JsonSubTypes.Type(value = Event.CreditRefused.class, name = "CreditRefused"),
        @JsonSubTypes.Type(value = Event.Cancelled.class, name = "Cancelled"),
        @JsonSubTypes.Type(value = Event.Finished.class, name = "Finished")})
public sealed interface Event {

    long at();

    record Opened(String wallet, long at) implements Event {}

    record ToppedUp(String topUpId, String wallet, long cents, long at) implements Event {}

    record Debited(String transferId, String from, String to, long cents, long at) implements Event {}

    /** A refusal is a fact too: auditors see every attempt and its reason. */
    record DebitRejected(String transferId, String from, String to, long cents, long at) implements Event {}

    record Credited(String transferId, String to, long cents, long at) implements Event {}

    /** Sticky: every later credit for this transfer ID gets the same "no", so a refund is safe. */
    record CreditRefused(String transferId, String to, long at) implements Event {}

    /** {@code refund > 0}: the debit is undone. {@code refund == 0}: no debit happened, and none ever will. */
    record Cancelled(String transferId, String from, long refund, long at) implements Event {}

    record Finished(String transferId, long at) implements Event {}
}
