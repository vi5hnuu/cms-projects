package com.example.wallet;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** One command waiting in a partition's inbox, its decision, and the caller's future reply. */
public final class Pending {
    private final Command command;
    private final CompletableFuture<Object> reply = new CompletableFuture<>();
    private Decision decision;

    Pending(Command command) {
        this.command = command;
    }

    public Command command() {
        return command;
    }

    /** Called once decided and applied; the reply is held back until {@link #reply()}. */
    public void record(Decision decision) {
        this.decision = decision;
    }

    public void reply() {
        reply.complete(decision.reply());
    }

    void fail(String why) {
        reply.completeExceptionally(new NoAnswer(why));
    }

    CompletableFuture<Object> future() {
        return reply;
    }

    public static List<Event> eventsOf(List<Pending> batch) {
        return batch.stream().flatMap(p -> p.decision.events().stream()).toList();
    }
}
