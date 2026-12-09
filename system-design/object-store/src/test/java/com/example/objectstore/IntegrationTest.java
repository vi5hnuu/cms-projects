package com.example.objectstore;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base of every integration test: identical annotations, so Spring caches one context (one PostgreSQL) for all.
 * The front end talks to six in-process data nodes over real HTTP. Segments are 64 KiB here, so a 200 KiB
 * object has four segments. The clock only moves forward, and each test uses its own bucket.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "store.segment-size=64KB", "store.write-deadline=500ms", "store.node-timeout=2s"})
@Import(Containers.class)
abstract class IntegrationTest {
    static final Instant START = Instant.parse("2026-03-06T06:12:00Z");
    static final int SEGMENT = 64 * 1024;
    private static final AtomicInteger BUCKETS = new AtomicInteger();

    @LocalServerPort int port;
    @Autowired TestClock clock;
    @Autowired OrphanSweeper sweeper;
    @Autowired DataNodes nodes;
    @Autowired MetadataService metadata;

    final HttpClient http = HttpClient.newHttpClient();
    final String bucket = "b" + BUCKETS.incrementAndGet();

    @DynamicPropertySource
    static void dataNodes(DynamicPropertyRegistry registry) {
        registry.add("store.nodes", LocalDataNodes::urls);
    }

    @BeforeEach
    void allNodesUp() throws IOException {
        LocalDataNodes.startAll();
    }

    HttpResponse<String> put(String key, byte[] body, String... headers) {
        return putAsync(key, body, headers).join();
    }

    CompletableFuture<HttpResponse<String>> putAsync(String key, byte[] body, String... headers) {
        return send(HttpRequest.newBuilder(uri(key)).PUT(HttpRequest.BodyPublishers.ofByteArray(body)), headers);
    }

    /** A PUT whose body is streamed from the given stream (chunked), so a test can pause or slow it. */
    CompletableFuture<HttpResponse<String>> putStream(String key, Supplier<InputStream> body, String... headers) {
        return send(HttpRequest.newBuilder(uri(key)).PUT(HttpRequest.BodyPublishers.ofInputStream(body)), headers);
    }

    HttpResponse<byte[]> get(String key) {
        try {
            return http.send(HttpRequest.newBuilder(uri(key)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    HttpResponse<String> delete(String key) {
        return send(HttpRequest.newBuilder(uri(key)).DELETE()).join();
    }

    private CompletableFuture<HttpResponse<String>> send(HttpRequest.Builder req, String... headers) {
        if (headers.length > 0) req.headers(headers);
        return http.sendAsync(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String key) {
        return URI.create("http://127.0.0.1:" + port + "/" + bucket + "/" + key);
    }

    ObjectId objectIdOf(String key) {
        return metadata.find(bucket, key).orElseThrow().objectId();
    }

    /** Object IDs with chunk files on any node. */
    static Set<ObjectId> idsOnNodes() throws IOException {
        Set<ObjectId> ids = new HashSet<>();
        for (int i = 0; i < LocalDataNodes.COUNT; i++) ids.addAll(LocalDataNodes.objectIds(i));
        return ids;
    }

    static boolean onEveryNode(ObjectId id) throws IOException {
        for (int i = 0; i < LocalDataNodes.COUNT; i++) {
            if (!LocalDataNodes.objectIds(i).contains(id)) return false;
        }
        return true;
    }

    int sweepAllNodes() throws IOException {
        int deleted = 0;
        for (DataNodeClient node : nodes.all()) deleted += sweeper.sweep(node);
        return deleted;
    }

    static byte[] randomBytes(int n, long seed) {
        byte[] b = new byte[n];
        new Random(seed).nextBytes(b);
        return b;
    }
}
