package com.example.ratelimiter.web;

import com.example.ratelimiter.RateLimitProperties;
import com.example.ratelimiter.RateLimitProperties.ApiKey;
import com.example.ratelimiter.rules.Descriptors;
import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Builds a request's descriptors: who is calling, on which plan, for which endpoint, from where. */
@Component
public class DescriptorResolver {

    private final Map<String, ApiKey> keys;
    private final boolean trustForwardedFor;

    public DescriptorResolver(RateLimitProperties props) {
        List<ApiKey> list = props.apiKeys() == null ? List.of() : props.apiKeys();
        this.keys = list.stream().collect(Collectors.toMap(ApiKey::key, Function.identity()));
        this.trustForwardedFor = props.trustForwardedFor();
    }

    public Descriptors of(HttpServletRequest request) {
        Map<String, String> d = new HashMap<>();
        d.put("endpoint", endpoint(request.getRequestURI()));
        d.put("ip64", ipPrefix(clientAddress(request)));
        ApiKey key = keys.get(bearer(request));
        d.put("authenticated", String.valueOf(key != null));   // unknown keys count as anonymous
        if (key != null) {
            d.put("key", key.key());
            d.put("account", key.account());
            d.put("plan", key.plan());
        }
        return new Descriptors(Map.copyOf(d));
    }

    /** /v1/renders -> renders. */
    static String endpoint(String path) {
        String[] parts = path.split("/");
        return parts.length > 2 ? parts[2] : "";
    }

    private static String bearer(HttpServletRequest request) {
        String h = request.getHeader("Authorization");
        return h != null && h.startsWith("Bearer ") ? h.substring(7).trim() : "";
    }

    /**
     * Only trust X-Forwarded-For behind your own proxy, and then only the address that proxy appended
     * (the last one): anything to its left is whatever the client wrote (article 270).
     */
    private String clientAddress(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (trustForwardedFor && xff != null && !xff.isBlank()) {
            String[] hops = xff.split(",");
            return hops[hops.length - 1].trim();
        }
        return request.getRemoteAddr();
    }

    /** IPv4: the address. IPv6: its /64 prefix, because one device can use any address in it. */
    static String ipPrefix(String address) {
        InetAddress a;
        try {
            a = InetAddress.ofLiteral(address);             // parses only, never resolves a name
        } catch (IllegalArgumentException e) {
            return address;
        }
        if (!(a instanceof Inet6Address)) return a.getHostAddress();
        byte[] b = a.getAddress();
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 8; i += 2) {
            s.append(Integer.toHexString(((b[i] & 0xff) << 8) | (b[i + 1] & 0xff))).append(':');
        }
        return s.append(":/64").toString();
    }
}
