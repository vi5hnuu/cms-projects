package com.example.ratelimiter.rules;

import java.util.Map;

/**
 * What the gateway knows about a request, as key-value pairs (Envoy's "descriptors", article 270):
 * plan, account, key, endpoint, ip64 and authenticated.
 */
public record Descriptors(Map<String, String> values) {

    public String get(String name) {
        return values.get(name);
    }

    /**
     * The hash tag every limit key of this request shares, so one script call can touch them all on a
     * Redis cluster (article 271): the account when known, otherwise the client's IP prefix.
     */
    public String hashTag() {
        return values.getOrDefault("account", values.get("ip64"));
    }
}
