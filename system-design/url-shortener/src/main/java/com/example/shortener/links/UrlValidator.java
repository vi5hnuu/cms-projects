package com.example.shortener.links;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** The URL must parse, be http or https with a host, and be at most 8,000 bytes (article 286). */
@Component
public class UrlValidator {
    static final int MAX_BYTES = 8_000;

    /** Returns the URL exactly as given (it is stored unchanged) or throws 400. */
    public String requireHttpUrl(String url) {
        if (url == null || url.isBlank()) throw ApiException.badRequest("long_url is required");
        if (url.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
            throw ApiException.badRequest("long_url is longer than " + MAX_BYTES + " bytes");
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw ApiException.badRequest("long_url is not a valid URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https"))
            throw ApiException.badRequest("long_url must use http or https");
        if (uri.getHost() == null) throw ApiException.badRequest("long_url has no host");
        return url;
    }
}
