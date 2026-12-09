package com.example.wallet;

import com.example.wallet.Command.Abort;
import com.example.wallet.Command.Balance;
import com.example.wallet.Command.Cancel;
import com.example.wallet.Command.Credit;
import com.example.wallet.Command.Debit;
import com.example.wallet.Command.Finish;
import com.example.wallet.Command.Open;
import com.example.wallet.Command.PendingBefore;
import com.example.wallet.Command.Status;
import com.example.wallet.Command.TopUp;
import com.example.wallet.WalletState.Outgoing;
import java.time.Clock;
import java.util.Optional;

/**
 * {@code decide(state, command)}: every rule of the wallet lives here. It reads the command, the
 * state and the clock, and never changes anything; the time it reads goes into the events, so
 * replay never needs it. Repeats get the recorded answer and produce no event.
 */
public final class WalletMachine {
    private final Clock clock;

    public WalletMachine(Clock clock) {
        this.clock = clock;
    }

    public Decision decide(WalletState state, Command command) {
        long at = Math.max(clock.millis(), state.lastAt());   // time never goes back within a partition
        return switch (command) {
            case Open c -> state.hasWallet(c.wallet())
                    ? Decision.reply(true)
                    : Decision.of(new Event.Opened(c.wallet(), at), true);
            case TopUp c -> topUp(state, c, at);
            case Debit c -> debit(state, c, at);
            case Abort c -> {
                Outgoing seen = state.outgoing(c.transferId());
                yield seen != null
                        ? Decision.reply(answer(seen))   // the debit did arrive: report it, change nothing
                        : Decision.of(new Event.Cancelled(c.transferId(), null, 0, at), DebitResult.CANCELLED);
            }
            case Cancel c -> {
                Outgoing seen = state.outgoing(c.transferId());
                if (seen == null) {
                    yield Decision.of(new Event.Cancelled(c.transferId(), null, 0, at), DebitResult.CANCELLED);
                }
                yield seen.status() == WalletState.Status.DEBITED
                        ? Decision.of(new Event.Cancelled(c.transferId(), seen.from(), seen.cents(), at),
                                DebitResult.REFUNDED)
                        : Decision.reply(answer(seen));
            }
            case Credit c -> {
                CreditResult seen = state.incoming(c.transferId());
                if (seen != null) {
                    yield Decision.reply(seen);                  // a repeat: same answer, no event
                }
                yield state.hasWallet(c.to())
                        ? Decision.of(new Event.Credited(c.transferId(), c.to(), c.cents(), at), CreditResult.CREDITED)
                        : Decision.of(new Event.CreditRefused(c.transferId(), c.to(), at), CreditResult.REFUSED);
            }
            case Finish c -> {
                Outgoing seen = state.outgoing(c.transferId());
                yield seen != null && seen.status() == WalletState.Status.DEBITED
                        ? Decision.of(new Event.Finished(c.transferId(), at), true)
                        : Decision.reply(true);
            }
            case Balance c -> Decision.reply(Optional.ofNullable(state.balance(c.wallet())));
            case Status c -> Decision.reply(Optional.ofNullable(state.outgoing(c.transferId())));
            case PendingBefore c -> Decision.reply(state.pendingBefore(c.at()));
            case Command.Totals c -> Decision.reply(state.totals());
        };
    }

    private static Decision topUp(WalletState state, TopUp c, long at) {
        WalletState.TopUp seen = state.topUp(c.topUpId());
        if (seen != null) {
            return Decision.reply(seen.equals(new WalletState.TopUp(c.wallet(), c.cents()))
                    ? TopUpResult.TOPPED_UP : TopUpResult.KEY_REUSED);
        }
        if (!state.hasWallet(c.wallet())) {
            return Decision.reply(TopUpResult.NO_SUCH_WALLET);
        }
        return Decision.of(new Event.ToppedUp(c.topUpId(), c.wallet(), c.cents(), at), TopUpResult.TOPPED_UP);
    }

    private static Decision debit(WalletState state, Debit c, long at) {
        Outgoing seen = state.outgoing(c.transferId());
        if (seen != null) {
            if (seen.status() == WalletState.Status.CANCELLED) {
                return Decision.reply(DebitResult.CANCELLED);   // the marker: a late debit never runs
            }
            boolean sameRequest = seen.from().equals(c.from()) && seen.to().equals(c.to()) && seen.cents() == c.cents();
            return Decision.reply(sameRequest ? answer(seen) : DebitResult.KEY_REUSED);
        }
        Long balance = state.balance(c.from());
        if (balance == null || balance < c.cents()) {
            return Decision.of(new Event.DebitRejected(c.transferId(), c.from(), c.to(), c.cents(), at),
                    DebitResult.REJECTED_FUNDS);
        }
        return Decision.of(new Event.Debited(c.transferId(), c.from(), c.to(), c.cents(), at), DebitResult.DEBITED);
    }

    /** The recorded outcome of a transfer, as a debit answer. */
    private static DebitResult answer(Outgoing seen) {
        return switch (seen.status()) {
            case DEBITED, FINISHED -> DebitResult.DEBITED;
            case REJECTED_FUNDS -> DebitResult.REJECTED_FUNDS;
            case CANCELLED -> DebitResult.CANCELLED;
            case REFUNDED -> DebitResult.REFUNDED;
        };
    }
}
