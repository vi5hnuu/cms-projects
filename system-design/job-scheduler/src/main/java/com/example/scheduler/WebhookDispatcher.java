package com.example.scheduler;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Push delivery: takes ready webhook runs with a lease, records "attempt n started" (the lease) before calling,
 * POSTs the payload with the run headers, and records the outcome. A 2xx is success; anything else, or no answer in
 * 30 s, is a failed attempt (RetryPolicy decides between retry wait and dead).
 */
@Component
public class WebhookDispatcher {
    static final Duration TIMEOUT = Duration.ofSeconds(30);
    static final int LEASE_SECONDS = 35;                     // the call's timeout plus a margin

    private final String owner = "dispatcher-" + UUID.randomUUID().toString().substring(0, 8);
    private final HttpClient http = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
    private final Runs runs;

    public WebhookDispatcher(Runs runs) {
        this.runs = runs;
    }

    /** One pass: claim up to 50 due runs, call them in parallel, return when all answered. */
    @Scheduled(fixedDelay = 200)
    public void dispatchDue() {
        List<ClaimedRun> claimed = runs.claimForWebhooks(owner, 50, LEASE_SECONDS);
        try (var calls = Executors.newVirtualThreadPerTaskExecutor()) {
            claimed.forEach(r -> calls.execute(() -> deliver(r)));
        }
    }

    void deliver(ClaimedRun r) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(r.targetUrl()))
            .timeout(TIMEOUT)
            .header("Content-Type", "application/json")
            .header("Scheduler-Run-Id", r.runId())                       // the customer's idempotency key
            .header("Scheduler-Attempt", Integer.toString(r.attempt()))
            .header("Scheduler-Scheduled-For", r.scheduledFor().toString())  // use this, not the wall clock
            .POST(HttpRequest.BodyPublishers.ofString(r.payload()))
            .build();
        try {
            int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status >= 200 && status < 300) {
                runs.complete(r.runId(), r.leaseToken());
            } else {
                runs.fail(r.runId(), r.leaseToken(), "HTTP " + status, RetryPolicy.retryable(status));
            }
        } catch (IOException e) {                                  // timeout, refused, reset: worth retrying
            runs.fail(r.runId(), r.leaseToken(), e.getClass().getSimpleName(), true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();                    // shutting down; the lease will expire
        }
    }
}
