package com.example.wallet;

import java.util.List;
import java.util.Optional;

/** Reproducibility: any past balance is the result of applying the events stamped before that moment. */
public final class Replay {
    private Replay() {}

    public static WalletState upTo(List<Event> events, long beforeMillis) {
        WalletState state = new WalletState();
        for (Event e : events) {
            if (e.at() >= beforeMillis) {
                break;                 // stamps only grow within a partition's log
            }
            state.apply(e);
        }
        return state;
    }

    public static Optional<Long> balanceAt(List<Event> events, String wallet, long beforeMillis) {
        return Optional.ofNullable(upTo(events, beforeMillis).balance(wallet));
    }
}
