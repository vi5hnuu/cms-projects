package com.example.shortener;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Everything configurable lives here; see application.yml for the defaults and why. */
@ConfigurationProperties("app")
public record AppProperties(
        String shortBaseUrl,
        String codeKey,
        int idBlockSize,
        Duration localCacheTtl,
        Duration redisTtl,
        int unknownCodesPerMinute,
        boolean trustForwardedFor,
        String adminKey,
        List<String> blockedHosts,
        int clickBufferCapacity,
        List<Account> accounts) {

    /** An API key and its account. A real system keeps hashed keys in a table; a list is enough here. */
    public record Account(String apiKey, long ownerId, int createsPerMinute) {}
}
