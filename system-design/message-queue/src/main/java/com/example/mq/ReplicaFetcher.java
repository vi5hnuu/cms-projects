package com.example.mq;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * On a follower: fetch from the leader in a loop, exactly like a consumer but with replicaId set and reading
 * up to the leader's log end. The fetch offset is the follower's log end, which is also how the leader learns
 * what the follower has. There is no separate replication protocol.
 */
class ReplicaFetcher implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger(ReplicaFetcher.class);
    private static final long MAX_WAIT_MS = 500;

    private final Partition partition;
    private final int brokerId;
    private final String leaderUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private volatile Thread thread;

    ReplicaFetcher(Partition partition, int brokerId, String leaderUrl) {
        this.partition = partition;
        this.brokerId = brokerId;
        this.leaderUrl = leaderUrl;
    }

    private void run() {
        String lastError = null;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                long offset = partition.log().endOffset();
                HttpRequest req = HttpRequest.newBuilder(URI.create(leaderUrl + "/fetch?replicaId=" + brokerId
                                + "&offset=" + offset + "&maxWaitMs=" + MAX_WAIT_MS))
                        .timeout(Duration.ofSeconds(5)).build();
                HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
                if (resp.statusCode() != 200)
                    throw new IllegalStateException("HTTP " + resp.statusCode() + " " + new String(resp.body()));
                long leaderHw = Long.parseLong(resp.headers().firstValue("X-High-Watermark").orElseThrow());
                partition.appendFromLeader(ByteBuffer.wrap(resp.body()), leaderHw);
                if (lastError != null) LOG.info("fetching from the leader again at offset {}", offset);
                lastError = null;
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                if (!e.toString().equals(lastError)) LOG.warn("fetch from leader failed: {}", e.toString());
                lastError = e.toString();
                try {
                    Thread.sleep(MAX_WAIT_MS);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    @Override
    public void start() {
        if (partition.isLeader()) return;                  // only followers fetch
        thread = Thread.ofPlatform().name("replica-fetcher").daemon().start(this::run);
    }

    @Override
    public void stop() {
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    @Override
    public boolean isRunning() {
        return thread != null;
    }
}
