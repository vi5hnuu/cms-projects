package com.example.crawler.url;

import java.net.URI;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The filter after normalization (articles 290 and 291): http(s) only, a length limit, no file types we never
 * parse, and "shape limits" against traps: path depth and the same segment repeated (/a/b/a/b/a/b/).
 */
public final class UrlFilter {
    public enum Reject { SCHEME, TOO_LONG, FILE_TYPE, TOO_DEEP, REPEATED_SEGMENTS }

    private static final Set<String> SKIPPED_EXTENSIONS = Set.of(
        "jpg", "jpeg", "png", "gif", "svg", "webp", "ico", "css", "js", "pdf", "zip", "gz", "tar", "mp3", "mp4",
        "avi", "mov", "exe", "dmg", "iso", "woff", "woff2");

    private final int maxLength;
    private final int maxPathSegments;

    public UrlFilter(int maxLength, int maxPathSegments) {
        this.maxLength = maxLength;
        this.maxPathSegments = maxPathSegments;
    }

    /** Empty when the normalized URL may enter the crawl, otherwise why not. */
    public Optional<Reject> check(String normalizedUrl) {
        URI u = URI.create(normalizedUrl);
        if (!"http".equals(u.getScheme()) && !"https".equals(u.getScheme())) return Optional.of(Reject.SCHEME);
        if (normalizedUrl.length() > maxLength) return Optional.of(Reject.TOO_LONG);
        String path = u.getRawPath();
        int dot = path.lastIndexOf('.');
        if (dot > path.lastIndexOf('/') && SKIPPED_EXTENSIONS.contains(path.substring(dot + 1).toLowerCase(Locale.ROOT))) {
            return Optional.of(Reject.FILE_TYPE);
        }
        Map<String, Integer> counts = new HashMap<>();
        int segments = 0;
        for (String seg : path.split("/")) {
            if (seg.isEmpty()) continue;
            segments++;
            if (counts.merge(seg, 1, Integer::sum) >= 3) return Optional.of(Reject.REPEATED_SEGMENTS);
        }
        if (segments > maxPathSegments) return Optional.of(Reject.TOO_DEEP);
        return Optional.empty();
    }
}
