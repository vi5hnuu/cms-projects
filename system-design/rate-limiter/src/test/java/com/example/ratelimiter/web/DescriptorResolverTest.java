package com.example.ratelimiter.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ratelimiter.RateLimitProperties;
import com.example.ratelimiter.RateLimitProperties.ApiKey;
import com.example.ratelimiter.RateLimitProperties.Store;
import com.example.ratelimiter.rules.Descriptors;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class DescriptorResolverTest {

    private static DescriptorResolver resolver(boolean trustForwardedFor) {
        return new DescriptorResolver(new RateLimitProperties(null, Store.REDIS, trustForwardedFor,
                List.of(new ApiKey("k_7f3a", "acct_2209", "free"))));
    }

    private static MockHttpServletRequest upload(String remote) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/v1/uploads");
        r.setRemoteAddr(remote);
        return r;
    }

    @Test
    void knownKeyGivesPlanAccountAndEndpoint() {
        MockHttpServletRequest r = upload("2001:db8:4a1:7c00::51");
        r.addHeader("Authorization", "Bearer k_7f3a");
        Descriptors d = resolver(false).of(r);
        assertThat(d.values()).containsEntry("plan", "free").containsEntry("account", "acct_2209")
                .containsEntry("key", "k_7f3a").containsEntry("endpoint", "uploads")
                .containsEntry("ip64", "2001:db8:4a1:7c00::/64").containsEntry("authenticated", "true");
        assertThat(d.hashTag()).isEqualTo("acct_2209");
    }

    @Test
    void unknownKeyIsAnonymousAndCountedPerIp() {
        MockHttpServletRequest r = upload("203.0.113.7");
        r.addHeader("Authorization", "Bearer k_guess");
        Descriptors d = resolver(false).of(r);
        assertThat(d.get("authenticated")).isEqualTo("false");
        assertThat(d.get("account")).isNull();
        assertThat(d.hashTag()).isEqualTo("203.0.113.7");
    }

    @Test
    void ipv6AddressesOfOneNetworkShareA64Prefix() {
        assertThat(DescriptorResolver.ipPrefix("2001:db8:4a1:7c00:1c2f:9a:3e4b:51"))
                .isEqualTo(DescriptorResolver.ipPrefix("2001:db8:4a1:7c00::9"))
                .isEqualTo("2001:db8:4a1:7c00::/64");
        assertThat(DescriptorResolver.ipPrefix("203.0.113.7")).isEqualTo("203.0.113.7");
    }

    @Test
    void forwardedForIsIgnoredUnlessTrustedAndThenOnlyTheLastHopCounts() {
        MockHttpServletRequest r = upload("10.0.0.5");     // our proxy
        r.addHeader("X-Forwarded-For", "198.51.100.1, 203.0.113.7");   // client-written, proxy-appended
        assertThat(resolver(false).of(r).get("ip64")).isEqualTo("10.0.0.5");
        assertThat(resolver(true).of(r).get("ip64")).isEqualTo("203.0.113.7");
    }
}
