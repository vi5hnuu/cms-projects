package com.example.wallet;

import com.example.wallet.WalletState.Outgoing;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The network between the coordinator and one partition, with faults chosen per call: a lost
 * request, a delayed one (delivered later by the test), a lost reply, or the coordinator dying
 * right after the reply arrives. Reads pass through untouched.
 */
final class FlakyNetwork implements PartitionClient {

    enum Fault { NONE, LOST_REQUEST, LATE, LOST_REPLY, COORDINATOR_DIES }

    /** Thrown out of the coordinator: it forgets everything it was doing. */
    static final class CoordinatorDied extends RuntimeException {}

    private final PartitionClient target;
    private final Function<String, Fault> faults;   // call name -> fault
    private final List<Runnable> late;               // delayed messages, delivered by the test

    FlakyNetwork(PartitionClient target, Function<String, Fault> faults, List<Runnable> late) {
        this.target = target;
        this.faults = faults;
        this.late = late;
    }

    private <T> T call(String name, Supplier<T> op) {
        Fault fault = faults.apply(name);
        switch (fault) {
            case LOST_REQUEST -> throw new NoAnswer("request lost");
            case LATE -> {
                late.add(() -> {
                    try {
                        op.get();
                    } catch (NoAnswer ignored) {
                        // the partition was down when it finally arrived
                    }
                });
                throw new NoAnswer("request delayed");
            }
            default -> { }
        }
        T reply = op.get();
        if (fault == Fault.LOST_REPLY) {
            throw new NoAnswer("reply lost");
        }
        if (fault == Fault.COORDINATOR_DIES) {
            throw new CoordinatorDied();
        }
        return reply;
    }

    @Override public DebitResult debit(String id, String from, String to, long cents) {
        return call("debit", () -> target.debit(id, from, to, cents));
    }

    @Override public DebitResult abort(String id) { return call("abort", () -> target.abort(id)); }

    @Override public CreditResult credit(String id, String to, long cents) {
        return call("credit", () -> target.credit(id, to, cents));
    }

    @Override public DebitResult cancel(String id) { return call("cancel", () -> target.cancel(id)); }

    @Override public void finishLater(String id) {
        if (faults.apply("finish") == Fault.NONE) {
            target.finishLater(id);
        }
    }

    @Override public void open(String wallet) { target.open(wallet); }
    @Override public TopUpResult topUp(String id, String wallet, long cents) { return target.topUp(id, wallet, cents); }
    @Override public Optional<Long> balance(String wallet) { return target.balance(wallet); }
    @Override public Optional<Outgoing> status(String id) { return target.status(id); }
    @Override public List<Outgoing> pendingBefore(long at) { return target.pendingBefore(at); }
    @Override public List<Event> durableEvents() { return target.durableEvents(); }
}
