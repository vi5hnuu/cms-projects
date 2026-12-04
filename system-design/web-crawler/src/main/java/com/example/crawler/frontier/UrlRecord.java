package com.example.crawler.frontier;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/** One URL the frontier hands out: its 64-bit key, where it lives, how important it is, and what we know from last time. */
public record UrlRecord(long fp, URI uri, Kind kind, int depth, double priority,
                        String etag, String lastModified, int attempts) {

    public enum Kind { PAGE, SITEMAP }

    public static UrlRecord of(long fp, String normalizedUrl, Kind kind, int depth, double priority) {
        return new UrlRecord(fp, URI.create(normalizedUrl), kind, depth, priority, null, null, 0);
    }

    /** The politeness unit: scheme-less host plus a non-default port (robots.txt is per scheme, host and port). */
    public String host() {
        return hostOf(uri);
    }

    public static String hostOf(URI uri) {
        return uri.getPort() == -1 ? uri.getHost() : uri.getHost() + ":" + uri.getPort();
    }

    public String url() {
        return uri.toString();
    }

    public String pathAndQuery() {
        String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        return uri.getRawQuery() == null ? path : path + "?" + uri.getRawQuery();
    }

    /** If-None-Match and If-Modified-Since from the previous fetch, so an unchanged page costs a 304. */
    public Map<String, String> conditionalHeaders() {
        Map<String, String> h = new LinkedHashMap<>();
        if (etag != null) h.put("If-None-Match", etag);
        if (lastModified != null) h.put("If-Modified-Since", lastModified);
        return h;
    }

    public UrlRecord withPriority(double p) {
        return new UrlRecord(fp, uri, kind, depth, p, etag, lastModified, attempts);
    }

    public UrlRecord nextAttempt() {
        return new UrlRecord(fp, uri, kind, depth, priority, etag, lastModified, attempts + 1);
    }
}
