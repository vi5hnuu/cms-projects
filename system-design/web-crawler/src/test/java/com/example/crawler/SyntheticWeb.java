package com.example.crawler;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

/**
 * The synthetic web of synthetic-web/SyntheticWeb.java in a container (the same JDK image and command as
 * docker-compose.yml), plus a client for its inspection port: the request log the tests check politeness and
 * robots compliance against.
 */
public final class SyntheticWeb {
    public static final String IMAGE = "eclipse-temurin:25.0.5.1_2-jdk-noble";

    /** One request as the site saw it; times in microseconds of the server's own monotonic clock. */
    public record Hit(long seq, String host, String target, int status, long startMicros, long endMicros,
                      int inFlightOnHost, String ifNoneMatch, String userAgent) {}

    private SyntheticWeb() {}

    @SuppressWarnings("resource")
    public static GenericContainer<?> container() {
        return new GenericContainer<>(IMAGE)
            .withCopyFileToContainer(MountableFile.forHostPath("synthetic-web/SyntheticWeb.java"), "/app/SyntheticWeb.java")
            .withCommand("java", "/app/SyntheticWeb.java")
            .withExposedPorts(80, 8081)
            .waitingFor(Wait.forHttp("/health").forPort(8081).withStartupTimeout(Duration.ofSeconds(60)));
    }

    public static String proxy(GenericContainer<?> web) {
        return web.getHost() + ":" + web.getMappedPort(80);
    }

    public static final class Client {
        private final HttpClient http = HttpClient.newHttpClient();
        private final String base;

        public Client(GenericContainer<?> web) {
            this.base = "http://" + web.getHost() + ":" + web.getMappedPort(8081);
        }

        public List<Hit> log() {
            return Arrays.stream(call("GET", "/log").split("\n")).filter(l -> !l.isBlank()).map(l -> {
                String[] f = l.split("\t", -1);
                return new Hit(Long.parseLong(f[0]), f[1], f[2], Integer.parseInt(f[3]), Long.parseLong(f[4]),
                    Long.parseLong(f[5]), Integer.parseInt(f[6]), f[7].equals("-") ? null : f[7], f[8]);
            }).toList();
        }

        public List<Hit> log(String host) {
            return log().stream().filter(h -> h.host().equals(host)).toList();
        }

        public void reset() {
            call("POST", "/reset");
        }

        /** Changes a page (a new version, a new ETag), optionally with the lastmod its sitemap reports. */
        public void bump(String host, String path, String lastmod) {
            String q = "/bump?host=" + host + "&path=" + URLEncoder.encode(path, StandardCharsets.UTF_8)
                + (lastmod == null ? "" : "&lastmod=" + lastmod);
            call("POST", q);
        }

        private String call(String method, String path) {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(base + path))
                    .method(method, HttpRequest.BodyPublishers.noBody()).build();
                return http.send(req, HttpResponse.BodyHandlers.ofString()).body();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }
}
