package com.example.filesync;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base of every integration test: identical annotations, so Spring caches one context and one PostgreSQL container.
 * Each test uses its own namespace, so tests never share journals or blocks. Calls go over real HTTP.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Containers.class)
@ActiveProfiles("test")
abstract class IntegrationTest {
    private static final AtomicLong NAMESPACES = new AtomicLong(7000);
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Value("${local.server.port}") int port;
    @Autowired TestClock clock;
    @Autowired JdbcClient db;
    @Autowired JsonMapper json;

    static long newNamespace() {
        return NAMESPACES.incrementAndGet();
    }

    /** Deterministic block contents of the given size: the same seed gives the same bytes, hence the same hash. */
    static byte[] bytes(int seed, int size) {
        byte[] b = new byte[size];
        new Random(seed).nextBytes(b);
        return b;
    }

    record Reply(int status, JsonNode body) {}

    Reply call(String method, String path, Object body) {
        try {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
            if (body instanceof byte[] raw) {
                request.header("Content-Type", "application/octet-stream").method(method, BodyPublishers.ofByteArray(raw));
            } else if (body != null) {
                request.header("Content-Type", "application/json")
                        .method(method, BodyPublishers.ofString(json.writeValueAsString(body)));
            } else {
                request.method(method, BodyPublishers.noBody());
            }
            var response = HTTP.send(request.build(), BodyHandlers.ofString());
            String text = response.body();
            return new Reply(response.statusCode(), text.isEmpty() ? null : json.readTree(text));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    Reply check(long ns, String... hashes) {
        return call("POST", "/v1/namespaces/" + ns + "/blocks:check", Map.of("hashes", List.of(hashes)));
    }

    Reply upload(long ns, byte[] data) {
        return call("PUT", "/v1/namespaces/" + ns + "/blocks/" + Blocks.sha256(data), data);
    }

    Reply commit(long ns, String fileId, String path, int parentRev, String device, String... hashes) {
        Map<String, Object> body = new HashMap<>();
        body.put("file_id", fileId);
        body.put("path", path);
        body.put("parent_rev", parentRev);
        body.put("blocks", List.of(hashes));
        body.put("device_id", device);
        return call("POST", "/v1/namespaces/" + ns + "/files:commit", body);
    }

    List<String> strings(JsonNode array) {
        return array.valueStream().map(JsonNode::asString).toList();
    }

    boolean stored(long ns, String hash) {
        return db.sql("SELECT count(*) FROM blocks WHERE ns_id = ? AND hash = ?").params(ns, hash)
                .query(Integer.class).single() == 1;
    }
}
