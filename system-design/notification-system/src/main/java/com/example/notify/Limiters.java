package com.example.notify;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** One bucket per provider, shared by every lane: FCM's quota is per project, not per worker (article 293). */
@Component
public class Limiters {
    private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();

    Limiters(NotifyProperties props) {
        props.providerRates().forEach((provider, rate) -> buckets.put(provider, new TokenBucket(rate, System::nanoTime)));
    }

    public TokenBucket forProvider(String provider) {
        TokenBucket b = buckets.get(provider);
        if (b == null) throw new IllegalArgumentException("no rate configured for provider " + provider);
        return b;
    }
}
