package com.example.objectstore;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** The front end's view of one data node. Failures come back as false / null, never as exceptions. */
public final class DataNodeClient {
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(1))
            .build();

    private final URI base;
    private final Duration timeout;

    public DataNodeClient(URI base, Duration timeout) {
        this.base = base;
        this.timeout = timeout;
    }

    public String id() {
        return base.getAuthority();
    }

    /** Completes with true once the node has the chunk on disk; false if it failed or is unreachable. */
    public CompletableFuture<Boolean> write(String chunk, byte[] bytes) {
        HttpRequest req = HttpRequest.newBuilder(base.resolve("/chunks/" + chunk)).timeout(timeout)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build();
        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.discarding())
                .thenApply(r -> r.statusCode() == 201)
                .exceptionally(e -> false);
    }

    /** Completes with the chunk's bytes, or null if it is missing, corrupt (the node checks the CRC) or unreachable. */
    public CompletableFuture<byte[]> read(String chunk) {
        HttpRequest req = HttpRequest.newBuilder(base.resolve("/chunks/" + chunk)).timeout(timeout).GET().build();
        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofByteArray())
                .thenApply(r -> r.statusCode() == 200 ? r.body() : null)
                .exceptionally(e -> null);
    }

    public List<ObjectId> objectIdsBornBefore(Instant cutoff) throws IOException {
        HttpRequest req = HttpRequest.newBuilder(base.resolve("/objects?bornBefore=" + cutoff.toEpochMilli()))
                .timeout(timeout).GET().build();
        String body = send(req, HttpResponse.BodyHandlers.ofString()).body();
        return body.isBlank() ? List.of() : Arrays.stream(body.split("\n")).map(ObjectId::parse).toList();
    }

    public void delete(ObjectId id) throws IOException {
        send(HttpRequest.newBuilder(base.resolve("/objects/" + id)).timeout(timeout).DELETE().build(),
                HttpResponse.BodyHandlers.discarding());
    }

    private <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) throws IOException {
        try {
            HttpResponse<T> res = HTTP.send(req, handler);
            if (res.statusCode() >= 300) throw new IOException(id() + " answered " + res.statusCode());
            return res;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }
}
