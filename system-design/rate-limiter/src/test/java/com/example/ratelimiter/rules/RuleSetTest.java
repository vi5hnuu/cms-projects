package com.example.ratelimiter.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.ratelimiter.rules.Limit.FixedWindow;
import com.example.ratelimiter.rules.Limit.SlidingWindow;
import com.example.ratelimiter.rules.Limit.TokenBucket;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class RuleSetTest {

    private final RuleSet cropwell = RuleSet.load(new ClassPathResource("rules/cropwell.yaml"));

    private static Descriptors free(String endpoint) {
        return new Descriptors(Map.of("plan", "free", "account", "acct_2209", "key", "k_7f3a",
                "endpoint", endpoint, "ip64", "2001:db8:4a1:7c00::/64", "authenticated", "true"));
    }

    @Test
    void everyMatchingRuleApplies() {
        assertThat(cropwell.match(free("uploads"))).extracting(Rule::name)
                .containsExactly("free-uploads", "account-daily");
        assertThat(cropwell.match(free("renders"))).extracting(Rule::name)
                .containsExactly("free-renders", "account-daily");
    }

    @Test
    void anonymousTrafficGetsOnlyPerIpRules() {
        Descriptors anon = new Descriptors(Map.of("endpoint", "sign-in", "ip64", "203.0.113.7", "authenticated", "false"));
        assertThat(cropwell.match(anon)).extracting(Rule::name).containsExactly("anonymous", "sign-in");
        assertThat(cropwell.match(anon).getFirst().shadow()).isTrue();
        assertThat(cropwell.match(anon).getLast().failMode()).isEqualTo(Rule.FailMode.CLOSED);
    }

    @Test
    void parsesTheThreeAlgorithms() {
        Map<String, Limit> limits = new java.util.HashMap<>();
        cropwell.rules().forEach(r -> limits.put(r.name(), r.limit()));
        assertThat(limits.get("free-renders")).isEqualTo(new TokenBucket(200, 20));
        assertThat(limits.get("sign-in")).isEqualTo(new TokenBucket(5_000, 5));
        assertThat(limits.get("free-uploads")).isEqualTo(new SlidingWindow(60, 60));
        assertThat(limits.get("account-daily")).isEqualTo(new FixedWindow(10_000, 86_400));
        // RateLimit-Policy for a bucket: q = burst, w = time to refill it (article 270)
        assertThat(limits.get("free-renders").quota()).isEqualTo(20);
        assertThat(limits.get("free-renders").windowSeconds()).isEqualTo(4);
    }

    @Test
    void rejectsMistakesAtLoadTime() {
        assertThatThrownBy(() -> RuleSet.parse("""
                - {name: a, per: key, sliding_window: {limit: 0, window_s: 60}}"""))
                .hasMessageContaining("limit must be");
        assertThatThrownBy(() -> RuleSet.parse("""
                - {name: a, per: key, token_bucket: {rate_per_s: 5, burst: 20}, shadwo: true}"""))
                .hasMessageContaining("unknown fields [shadwo]");
        assertThatThrownBy(() -> RuleSet.parse("""
                - {name: a, per: key, token_bucket: {rate_per_s: 3, burst: 20}}"""))
                .hasMessageContaining("whole number of milliseconds");
        assertThatThrownBy(() -> RuleSet.parse("""
                - {name: a, per: user, token_bucket: {rate_per_s: 5, burst: 20}}"""))
                .hasMessageContaining("per must be");
        assertThatThrownBy(() -> RuleSet.parse("""
                - {name: a, per: key, token_bucket: {rate_per_s: 5, burst: 20}, fixed_window: {limit: 5, window: day}}"""))
                .hasMessageContaining("exactly one");
        assertThatThrownBy(() -> RuleSet.parse("""
                - {name: a, per: key, token_bucket: {rate_per_s: 5, burst: 20}}
                - {name: a, per: key, token_bucket: {rate_per_s: 5, burst: 20}}"""))
                .hasMessageContaining("duplicate");
    }
}
