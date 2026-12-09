package com.example.objectstore;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** How many chunk writes of one segment were durable by the deadline, and which nodes are missing theirs. */
record Acks(int durable, List<Integer> missing) {

    /** Waits for all writes, but only until the deadline: one slow disk must not stall every PUT. */
    static Acks await(List<CompletableFuture<Boolean>> writes, Duration deadline) {
        try {
            CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)).get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | ExecutionException e) {
            // stragglers and failures count as missing below
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        int durable = 0;
        List<Integer> missing = new ArrayList<>();
        for (int i = 0; i < writes.size(); i++) {
            if (Boolean.TRUE.equals(writes.get(i).getNow(false))) durable++;
            else missing.add(i);
        }
        return new Acks(durable, missing);
    }
}
