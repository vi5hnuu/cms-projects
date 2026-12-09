package com.example.wallet;

import java.util.Optional;

/**
 * Part 2's debit-first saga over event-sourced partitions. The coordinator remembers nothing:
 * the transfer record is part of the sender partition's state, so a coordinator that dies
 * mid-transfer loses nothing, and the recovery job finishes the work.
 */
public final class TransferCoordinator {
    private final Partitions partitions;
    private final Retry retry;

    public TransferCoordinator(Partitions partitions, Retry retry) {
        this.partitions = partitions;
        this.retry = retry;
    }

    public TransferResult transfer(TransferCommand cmd) {
        String transferId = TransferIds.transfer(cmd.from(), cmd.idempotencyKey());
        PartitionClient sender = partitions.of(cmd.from());
        Optional<DebitResult> answer = retry
                .untilAnswered(() -> sender.debit(transferId, cmd.from(), cmd.to(), cmd.amount()))
                .or(() -> retry.untilAnswered(() -> sender.abort(transferId))); // no answer: make sure it never happens
        if (answer.isEmpty()) {
            return TransferResult.pending(transferId);            // outcome unknown; a retry with the key resolves it
        }
        DebitResult debit = answer.get();
        if (debit != DebitResult.DEBITED) {                       // REJECTED_FUNDS, KEY_REUSED, CANCELLED, REFUNDED
            return TransferResult.rejected(transferId, debit.reason());
        }
        return forward(transferId, cmd.from(), cmd.to(), cmd.amount());
    }

    /** Everything after the debit. The recovery job calls this for transfers left pending. */
    public TransferResult forward(String transferId, String from, String to, long amount) {
        // The point of no return: from here the transfer only moves forward.
        Optional<CreditResult> credit = retry.untilAnswered(
                () -> partitions.of(to).credit(transferId, to, amount));
        if (credit.isEmpty()) {
            return TransferResult.pending(transferId);            // 202; the recovery job continues
        }
        if (credit.get() == CreditResult.REFUSED) {               // a definite, recorded "no": safe to refund
            if (retry.untilAnswered(() -> partitions.of(from).cancel(transferId)).isEmpty()) {
                return TransferResult.pending(transferId);        // refund not confirmed yet; recovery redoes it
            }
            return TransferResult.rejected(transferId, "receiver_unavailable");
        }
        partitions.of(from).finishLater(transferId);              // off the critical path
        return TransferResult.completed(transferId);
    }
}
