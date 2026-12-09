package com.example.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base of every integration test: identical annotations, so Spring caches one context and one set of
 * containers. Each test creates its own uploads and videos, so tests never share rows.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Containers.class)
@ActiveProfiles("test")
abstract class IntegrationTest {
    static final Instant START = Instant.parse("2027-01-12T09:00:00Z");
    static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort int port;
    @Autowired TestClock clock;
    @Autowired JdbcClient db;
    @Autowired JsonMapper json;
    @Autowired Storage storage;
    @Autowired JobQueue queue;
    @Autowired Worker worker;
    @Autowired UploadService uploads;

    @BeforeEach
    void resetClockAndQueue() {
        clock.set(START);
        // Park what earlier tests left in the shared queue, so each test runs only its own jobs.
        db.sql("UPDATE jobs SET state = 'failed', last_error = 'parked by test' WHERE state IN ('pending', 'running')").update();
    }

    record Response(int status, JsonNode body) {}

    Response api(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return new Response(r.statusCode(), r.body().isEmpty() ? null : json.readTree(r.body()));
    }

    /** POST /v1/uploads; returns the response body (upload_id, video_id, parts, ...). */
    JsonNode createUpload(String filename, long size) throws Exception {
        Response r = api("POST", "/v1/uploads", "{\"filename\":\"%s\",\"size_bytes\":%d}".formatted(filename, size));
        assertThat(r.status()).isEqualTo(201);
        return r.body();
    }

    /** The pre-signed URL of each part, from the batch endpoint. Index 0 is part 1. */
    List<String> partUrls(JsonNode upload) throws Exception {
        List<String> urls = new ArrayList<>();
        JsonNode batch = api("GET", "/v1/uploads/" + upload.get("upload_id").asString() + "/parts?from=1&count=20", null)
                .body().get("part_urls");
        for (JsonNode p : batch) urls.add(p.get("url").asString());
        return urls;
    }

    /** PUT one part straight to the object store with its pre-signed URL; returns the HTTP status. */
    static int putPart(String url, byte[] bytes) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    static byte[] part(byte[] file, int partNumber) {
        int from = (partNumber - 1) * UploadService.PART_SIZE;
        return Arrays.copyOfRange(file, from, Math.min(file.length, from + UploadService.PART_SIZE));
    }

    /** Creates an upload, sends every part and completes it. Returns the video ID. */
    String uploadAndComplete(String filename, byte[] file) throws Exception {
        JsonNode u = createUpload(filename, file.length);
        List<String> urls = partUrls(u);
        for (int n = 1; n <= urls.size(); n++) assertThat(putPart(urls.get(n - 1), part(file, n))).isEqualTo(200);
        assertThat(api("POST", "/v1/uploads/" + u.get("upload_id").asString() + ":complete", null).status()).isEqualTo(202);
        return u.get("video_id").asString();
    }

    JsonNode video(String videoId) throws Exception {
        return api("GET", "/v1/videos/" + videoId, null).body();
    }

    /** Runs jobs one at a time until none is runnable. */
    int runUntilIdle() {
        int ran = 0;
        while (worker.runOnce()) ran++;
        return ran;
    }

    int jobs(String videoId, String nameLike) {
        return db.sql("SELECT count(*) FROM jobs WHERE video_id = ? AND name LIKE ?").params(videoId, nameLike)
                .query(Integer.class).single();
    }

    static byte[] randomBytes(int n, long seed) {
        byte[] b = new byte[n];
        new Random(seed).nextBytes(b);
        return b;
    }

    /**
     * A generated test clip (moving test pattern, no audio) at a constant 5 Mbit/s, so even a short clip
     * spans several 5 MiB parts.
     */
    static byte[] clip(int seconds, int width, int height) throws Exception {
        Path out = Files.createTempFile("clip", ".mp4");
        Ffmpeg.check(List.of("ffmpeg", "-y", "-loglevel", "error",
                "-f", "lavfi", "-i", "testsrc2=size=%dx%d:rate=24".formatted(width, height), "-t", String.valueOf(seconds),
                "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                "-b:v", "5M", "-minrate", "5M", "-maxrate", "5M", "-bufsize", "1M", "-x264-params", "nal-hrd=cbr",
                "-movflags", "+faststart", out.toString()));
        byte[] bytes = Files.readAllBytes(out);
        Files.delete(out);
        return bytes;
    }

    /** An anonymous GET, as a player (or a CDN filling its cache) would make it. */
    static HttpResponse<String> fetch(String url) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
