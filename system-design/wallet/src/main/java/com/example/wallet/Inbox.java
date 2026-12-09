package com.example.wallet;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** The partition's queue of commands. Many callers put; one thread drains in batches. */
final class Inbox {
    private final LinkedBlockingQueue<Pending> queue = new LinkedBlockingQueue<>();
    private volatile boolean closed;

    CompletableFuture<Object> offer(Command command) {
        Pending pending = new Pending(command);
        queue.add(pending);
        if (closed) {
            failAll("partition is down");
        }
        return pending.future();
    }

    /**
     * Waits up to 50 ms for a first command, then takes more until the batch is full or
     * {@code maxWait} has passed, whichever comes first. Empty if nothing arrived.
     */
    List<Pending> drain(int maxBatch, Duration maxWait) throws InterruptedException {
        List<Pending> batch = new ArrayList<>();
        Pending first = queue.poll(50, TimeUnit.MILLISECONDS);
        if (first == null) {
            return batch;
        }
        batch.add(first);
        long deadline = System.nanoTime() + maxWait.toNanos();
        while (batch.size() < maxBatch) {
            queue.drainTo(batch, maxBatch - batch.size());
            long left = deadline - System.nanoTime();
            if (batch.size() >= maxBatch || left <= 0) {
                break;
            }
            Pending next = queue.poll(left, TimeUnit.NANOSECONDS);
            if (next == null) {
                break;
            }
            batch.add(next);
        }
        return batch;
    }

    void close() {
        closed = true;
        failAll("partition is down");
    }

    private void failAll(String why) {
        Pending p;
        while ((p = queue.poll()) != null) {
            p.fail(why);
        }
    }
}
