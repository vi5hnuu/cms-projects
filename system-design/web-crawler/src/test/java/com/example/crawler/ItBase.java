package com.example.crawler;

import com.example.crawler.crawl.CrawlLoop;
import com.example.crawler.crawl.CrawlerLifecycle;
import com.example.crawler.crawl.UrlRepository;
import com.example.crawler.frontier.Frontier;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared setup of the integration tests: one Spring context (same annotations everywhere, so it's cached),
 * real PostgreSQL and the synthetic web, a clean slate before each test, and small helpers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Containers.class)
@ActiveProfiles("test")
public abstract class ItBase {
    @LocalServerPort int port;
    @Autowired protected TestClock clock;
    @Autowired protected JdbcClient db;
    @Autowired protected CrawlLoop loop;
    @Autowired protected Frontier frontier;
    @Autowired protected UrlRepository urls;
    @Autowired protected CrawlerLifecycle lifecycle;
    @Autowired GenericContainer<?> syntheticWeb;

    protected SyntheticWeb.Client web;
    protected CrawlDriver driver;
    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void cleanSlate() {
        db.sql("TRUNCATE pages_fetched, contents, urls, hosts").update();
        clock.set(TestClock.START);
        lifecycle.recover();                      // empties the frontier, the host map and the seen-set
        web = new SyntheticWeb.Client(syntheticWeb);
        web.reset();
        driver = new CrawlDriver(loop, frontier, urls, clock);
    }

    protected HttpResponse<String> call(String method, String path, String body) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .build();
            return http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    protected JsonNode json(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    protected JsonNode seed(String... urls) {
        String list = List.of(urls).stream().map(u -> "\"" + u + "\"").collect(Collectors.joining(","));
        return json(call("POST", "/v1/seeds", "{\"urls\":[" + list + "]}"));
    }

    protected JsonNode host(String host) {
        return json(call("GET", "/v1/hosts/" + host, null));
    }

    protected JsonNode urlRecord(String url) {
        return json(call("GET", "/v1/urls?url=" + URLEncoder.encode(url, StandardCharsets.UTF_8), null));
    }

    /** The pages.fetched events, as the indexer would read them. */
    protected List<JsonNode> events() {
        return json(call("GET", "/v1/events?after=0&limit=1000", null)).valueStream().toList();
    }

    protected List<JsonNode> events(String host) {
        return events().stream().filter(e -> URI.create(e.get("url").asString()).getHost().equals(host)).toList();
    }

    protected JsonNode event(String url) {
        return events().stream().filter(e -> e.get("url").asString().equals(url)).findFirst().orElseThrow(
            () -> new AssertionError("no event for " + url));
    }

    protected static Instant at(JsonNode event) {
        return Instant.parse(event.get("fetched_at").asString());
    }

    protected List<String> targets(String host) {
        return web.log(host).stream().map(SyntheticWeb.Hit::target).toList();
    }
}
