package com.example.kvstore.node;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** Waiting for the fastest n of several replica calls. */
public final class Quorum {

    private Quorum() {
    }

    /**
     * Returns as soon as n calls succeeded, as soon as so many failed that n can no longer succeed, or when the
     * timeout expires, with the successful results so far (fewer than n means the quorum wasn't reached).
     */
    public static <T> List<T> firstN(List<CompletableFuture<T>> calls, int n, Duration timeout) {
        List<T> results = new ArrayList<>();
        AtomicInteger failures = new AtomicInteger();
        CompletableFuture<Void> decided = new CompletableFuture<>();
        for (CompletableFuture<T> call : calls) {
            call.whenComplete((value, error) -> {
                synchronized (results) {
                    if (error == null) {
                        results.add(value);
                    } else {
                        failures.incrementAndGet();
                    }
                    if (results.size() >= n || failures.get() > calls.size() - n) {
                        decided.complete(null);
                    }
                }
            });
        }
        try {
            decided.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | ExecutionException e) {
            // fall through with what we have
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (results) {
            return List.copyOf(results.subList(0, Math.min(n, results.size())));
        }
    }
}
