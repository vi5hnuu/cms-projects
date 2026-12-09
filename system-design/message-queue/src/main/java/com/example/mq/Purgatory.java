package com.example.mq;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Where acks=all produce requests wait until the high watermark passes their batch (Kafka calls it purgatory).
 * A request that waits longer than its timeout fails with REQUEST_TIMED_OUT; the batch stays in the log, and
 * the producer's retry is answered from the producer-state table with the same offset.
 */
class Purgatory {
    private record Waiter(long requiredOffset, long baseOffset, CompletableFuture<Long> future) {}

    private final List<Waiter> waiting = new ArrayList<>();

    synchronized CompletableFuture<Long> await(long requiredOffset, long baseOffset, long highWatermark, long timeoutMs) {
        if (highWatermark >= requiredOffset) return CompletableFuture.completedFuture(baseOffset);
        Waiter w = new Waiter(requiredOffset, baseOffset, new CompletableFuture<>());
        waiting.add(w);
        CompletableFuture.delayedExecutor(timeoutMs, TimeUnit.MILLISECONDS).execute(() -> {
            if (w.future.completeExceptionally(new MqException(ErrorCode.REQUEST_TIMED_OUT,
                    "offsets below " + requiredOffset + " not replicated to the ISR within " + timeoutMs + " ms")))
                remove(w);
        });
        return w.future;
    }

    /** Every request whose batch lies wholly below the new high watermark gets its answer. */
    synchronized void completeUpTo(long highWatermark) {
        for (var it = waiting.iterator(); it.hasNext(); ) {
            Waiter w = it.next();
            if (w.requiredOffset <= highWatermark) {
                w.future.complete(w.baseOffset);
                it.remove();
            }
        }
    }

    private synchronized void remove(Waiter w) {
        waiting.remove(w);
    }

    synchronized int size() {
        return waiting.size();
    }
}
