package com.example.wallet;

import com.example.wallet.WalletState.Outgoing;
import java.util.List;
import java.util.Optional;

/**
 * How the coordinator talks to one partition. Every call can throw {@link NoAnswer}, which
 * means "unknown": the command may or may not have been applied.
 */
public interface PartitionClient {

    void open(String wallet);

    TopUpResult topUp(String topUpId, String wallet, long cents);

    DebitResult debit(String transferId, String from, String to, long cents);

    DebitResult abort(String transferId);

    CreditResult credit(String transferId, String to, long cents);

    DebitResult cancel(String transferId);

    /** Queues the finish step and returns at once; if it is lost, the recovery job redoes it. */
    void finishLater(String transferId);

    Optional<Long> balance(String wallet);

    Optional<Outgoing> status(String transferId);

    List<Outgoing> pendingBefore(long at);

    /** The durable events, oldest first, for replaying the past. */
    List<Event> durableEvents();
}
