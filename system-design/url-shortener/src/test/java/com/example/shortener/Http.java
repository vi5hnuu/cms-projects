package com.example.shortener;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A small HTTP client for the tests. It never follows redirects: the 301 itself is what we test. */
public class Http {
    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private final String base;

    public Http(int port) {
        this.base = "http://localhost:" + port;
    }

    public HttpResponse<String> send(String method, String path, String body, String... headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) b.header("Content-Type", "application/json");
        if (headers.length > 0) b.headers(headers);
        try {
            return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public HttpResponse<String> get(String path, String... headers) {
        return send("GET", path, null, headers);
    }

    /** POST /v1/links as the account with this API key. */
    public HttpResponse<String> create(String apiKey, String body, String... extraHeaders) {
        String[] headers = new String[extraHeaders.length + 2];
        headers[0] = "Authorization";
        headers[1] = "Bearer " + apiKey;
        System.arraycopy(extraHeaders, 0, headers, 2, extraHeaders.length);
        return send("POST", "/v1/links", body, headers);
    }

    /** Creates a link and returns its code; fails the test unless the answer is 201. */
    public String createCode(String apiKey, String body) {
        HttpResponse<String> r = create(apiKey, body);
        if (r.statusCode() != 201) throw new AssertionError("create failed: " + r.statusCode() + " " + r.body());
        return json(r).get("code").asString();
    }

    public JsonNode json(HttpResponse<String> r) {
        return json.readTree(r.body());
    }
}
