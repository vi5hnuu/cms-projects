package com.example.wallet;

/**
 * What a partition is asked to do. A command may still be refused; {@link WalletMachine#decide}
 * turns it into events (facts). Queries travel the same queue, so a read sees every command sent
 * before it and is answered only after their events are durable.
 */
public sealed interface Command {

    record Open(String wallet) implements Command {}

    /** Money arriving from outside (the payment system, articles 343 to 345). */
    record TopUp(String topUpId, String wallet, long cents) implements Command {}

    /** Step 1 on the sender's partition: take the money into transit and remember the transfer. */
    record Debit(String transferId, String from, String to, long cents) implements Command {}

    /** The debit got no answer: make sure it never happens (leave a marker) or report what did. */
    record Abort(String transferId) implements Command {}

    /** Step 2 on the receiver's partition, once per transfer ID. */
    record Credit(String transferId, String to, long cents) implements Command {}

    /** After a definite refusal from the receiver: refund the debit. */
    record Cancel(String transferId) implements Command {}

    /** Step 3 on the sender's partition, off the critical path. */
    record Finish(String transferId) implements Command {}

    record Balance(String wallet) implements Command {}

    record Status(String transferId) implements Command {}

    /** Transfers debited before {@code at} and not finished: the recovery job's work list. */
    record PendingBefore(long at) implements Command {}

    /** The state hash and money totals, for audits and tests. */
    record Totals() implements Command {}
}
