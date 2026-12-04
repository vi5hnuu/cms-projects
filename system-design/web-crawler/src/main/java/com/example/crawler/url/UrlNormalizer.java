package com.example.crawler.url;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Article 290's normalization, so one page's many spellings get one fingerprint. The safe RFC 3986 steps
 * (lowercase scheme and host, drop the default port, decode percent-encoded unreserved characters and
 * uppercase the others, remove dot segments) plus crawler policies (drop the fragment, drop tracking and
 * session parameters, sort the query). Paths stay case-sensitive; a trailing slash stays significant.
 */
public final class UrlNormalizer {
    private static final Pattern PERCENT = Pattern.compile("%([0-9A-Fa-f]{2})");
    private static final List<String> DROP_PARAMS = List.of("utm_", "sessionid", "fbclid", "gclid");

    private UrlNormalizer() {}

    /** Resolves a link found on {@code base} and normalizes it; empty if it isn't a usable URL. */
    public static Optional<String> resolve(URI base, String href) {
        try {
            URI link = new URI(href.strip());
            return normalize(base.resolve(link).toString());
        } catch (URISyntaxException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public static Optional<String> normalize(String url) {
        URI u;
        try {
            u = new URI(url.strip());
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
        if (u.getScheme() == null || u.getHost() == null) return Optional.empty();
        String scheme = u.getScheme().toLowerCase(Locale.ROOT);
        int defaultPort = switch (scheme) {
            case "http" -> 80;
            case "https" -> 443;
            default -> -2;                                   // mailto:, javascript:, ftp: ... not ours
        };
        if (defaultPort == -2) return Optional.empty();
        String host = u.getHost().toLowerCase(Locale.ROOT);
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        String port = (u.getPort() == -1 || u.getPort() == defaultPort) ? "" : ":" + u.getPort();
        String rawPath = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath();
        String path = removeDots(fixPercent(rawPath));
        String query = "";
        if (u.getRawQuery() != null) {
            List<String> params = new ArrayList<>();
            for (String p : fixPercent(u.getRawQuery()).split("&")) {
                String lower = p.toLowerCase(Locale.ROOT);
                if (!p.isEmpty() && DROP_PARAMS.stream().noneMatch(lower::startsWith)) params.add(p);
            }
            params.sort(null);
            if (!params.isEmpty()) query = "?" + String.join("&", params);
        }
        return Optional.of(scheme + "://" + host + port + path + query);   // the #fragment is dropped
    }

    /** %73 -> s (unreserved characters), %2f -> %2F (everything else keeps its encoding, in uppercase hex). */
    static String fixPercent(String s) {
        Matcher m = PERCENT.matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            char ch = (char) Integer.parseInt(m.group(1), 16);
            boolean unreserved = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                || ch == '-' || ch == '.' || ch == '_' || ch == '~';
            m.appendReplacement(out, Matcher.quoteReplacement(unreserved ? String.valueOf(ch) : "%" + m.group(1).toUpperCase(Locale.ROOT)));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** /a/b/../c/./d -> /a/c/d, keeping a trailing slash. */
    static String removeDots(String path) {
        String[] segs = path.split("/", -1);
        List<String> in = Arrays.asList(segs).subList(1, segs.length);
        List<String> out = new ArrayList<>();
        for (String seg : in) {
            if (seg.equals("..")) {
                if (!out.isEmpty()) out.removeLast();
            } else if (!seg.equals(".")) {
                out.add(seg);
            }
        }
        if (!in.isEmpty() && (in.getLast().equals(".") || in.getLast().equals(".."))) out.add("");
        return "/" + String.join("/", out);
    }
}
