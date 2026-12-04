package com.example.crawler.fetch;

import com.example.crawler.fetch.FetchResult.Outcome;
import com.example.crawler.frontier.UrlRecord;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/**
 * Turns an HTTP response into a {@link FetchResult}. The body is read only for 200 answers of a type we
 * parse, through gzip if compressed, and capped AFTER decompression (a small gzip body can expand to
 * gigabytes). The whole fetch has a deadline: a server dripping one byte a minute gets cut off.
 */
public class FetchResults {
    private final Clock clock;
    private final Duration deadline;
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().daemon().name("fetch-deadline").factory());

    public FetchResults(Clock clock, Duration deadline) {
        this.clock = clock;
        this.deadline = deadline;
    }

    public FetchResult from(UrlRecord url, HttpResponse<InputStream> resp, int maxBodyBytes, long startedNanos) {
        int status = resp.statusCode();
        String type = resp.headers().firstValue("Content-Type").orElse("");
        String location = resp.headers().firstValue("Location")
            .map(l -> resp.uri().resolve(URI.create(l.strip())).toString()).orElse(null);
        Outcome outcome = classify(status);
        byte[] body = null;
        boolean truncated = false;
        try (InputStream in = resp.body()) {
            if (outcome == Outcome.FETCHED && wanted(url, type)) {
                boolean gzip = resp.headers().firstValue("Content-Encoding").map(e -> e.equalsIgnoreCase("gzip")).orElse(false);
                long left = deadline.toNanos() - (System.nanoTime() - startedNanos);
                ScheduledFuture<?> cut = watchdog.schedule(() -> closeQuietly(in), Math.max(left, 1), TimeUnit.NANOSECONDS);
                try {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    truncated = readCapped(gzip ? new GZIPInputStream(in) : in, out, maxBodyBytes);
                    body = out.toByteArray();
                } finally {
                    cut.cancel(false);
                }
            }
        } catch (IOException e) {
            return FetchResult.networkError(url, e, startedNanos);
        }
        return new FetchResult(url, outcome, status, resp.uri(), 0, type, body, truncated,
            resp.headers().firstValue("ETag").orElse(null), resp.headers().firstValue("Last-Modified").orElse(null),
            location, resp.headers().firstValue("Retry-After").map(this::retryAfter).orElse(null),
            Duration.ofNanos(System.nanoTime() - startedNanos), null);
    }

    static Outcome classify(int status) {
        if (status == 304) return Outcome.NOT_MODIFIED;
        if (status >= 200 && status < 300) return Outcome.FETCHED;
        if (status >= 300 && status < 400) return Outcome.REDIRECTED;
        if (status == 404 || status == 410) return Outcome.GONE;
        if (status == 429 || status == 503) return Outcome.SLOW_DOWN;
        if (status >= 500) return Outcome.SERVER_ERROR;
        return Outcome.CLIENT_ERROR;
    }

    /** We asked for HTML (or a sitemap's XML); anything else is dropped unread. */
    private static boolean wanted(UrlRecord url, String contentType) {
        String t = contentType.toLowerCase(Locale.ROOT);
        return url.kind() == UrlRecord.Kind.SITEMAP
            ? t.contains("xml") || t.startsWith("text/plain")
            : t.startsWith("text/html") || t.startsWith("application/xhtml+xml");
    }

    /** Copies at most {@code max} bytes; true if there was more (the rest is never read). */
    static boolean readCapped(InputStream in, ByteArrayOutputStream out, int max) throws IOException {
        byte[] buf = new byte[16 * 1024];
        int total = 0;
        int n;
        while ((n = in.read(buf, 0, Math.min(buf.length, max - total + 1))) > 0) {
            if (total + n > max) {
                out.write(buf, 0, max - total);
                return true;
            }
            out.write(buf, 0, n);
            total += n;
        }
        return false;
    }

    /** Retry-After is either seconds or an HTTP date. */
    Duration retryAfter(String value) {
        try {
            return Duration.ofSeconds(Long.parseLong(value.strip()));
        } catch (NumberFormatException e) {
            try {
                Duration d = Duration.between(clock.instant(), ZonedDateTime.parse(value.strip(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
                return d.isNegative() ? Duration.ZERO : d;
            } catch (DateTimeParseException ignored) {
                return null;
            }
        }
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // closing is how the deadline cuts a slow body off
        }
    }
}
