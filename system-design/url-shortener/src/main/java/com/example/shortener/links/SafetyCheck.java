package com.example.shortener.links;

import com.example.shortener.AppProperties;
import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * The synchronous safety check at creation (article 288): refuse destinations on the blocklist
 * with 422. The project uses a small exact set of blocked hosts (and their subdomains); a real
 * service checks a filter of millions of entries plus a threat-intelligence feed, then scans
 * new links asynchronously.
 */
@Component
public class SafetyCheck {
    private final Set<String> blockedHosts;

    public SafetyCheck(AppProperties props) {
        this.blockedHosts = props.blockedHosts().stream()
                .map(h -> h.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    }

    public void requireNotBlocked(String url) {
        String host = canonicalHost(url);
        for (String h = host; h != null; h = parent(h)) {
            if (blockedHosts.contains(h))
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "The destination is on a malware or phishing list");
        }
    }

    // Normalized for the check only; the stored URL stays exactly as given.
    private static String canonicalHost(String url) {
        String host = URI.create(url).getHost().toLowerCase(Locale.ROOT);
        return host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
    }

    private static String parent(String host) {
        int dot = host.indexOf('.');
        return dot < 0 ? null : host.substring(dot + 1);
    }
}
