package com.example.ratelimiter;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;

/**
 * Settings under {@code ratelimit.*}. The Redis timeout (20 ms, article 270) is Spring's own
 * {@code spring.data.redis.timeout}, since every Redis call this service makes is a limiter call.
 *
 * @param rules             the rules file (article 270's YAML format)
 * @param store             where counters live: {@code redis} (shared by all instances) or
 *                          {@code local} (each instance counts alone, like NGINX limit_req)
 * @param trustForwardedFor take the client address from X-Forwarded-For; only behind your own proxy
 * @param apiKeys           the demo's API keys; a real gateway would ask an auth service
 */
@ConfigurationProperties("ratelimit")
public record RateLimitProperties(Resource rules, Store store, boolean trustForwardedFor, List<ApiKey> apiKeys) {

    public enum Store { REDIS, LOCAL }

    public record ApiKey(String key, String account, String plan) {}
}
