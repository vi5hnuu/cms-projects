package com.example.ratelimiter.rules;

import com.example.ratelimiter.rules.Limit.FixedWindow;
import com.example.ratelimiter.rules.Limit.SlidingWindow;
import com.example.ratelimiter.rules.Limit.TokenBucket;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.Resource;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * The rules from the rules file, validated once at load (article 270: no limit of 0 by typo, no unknown
 * fields). Every rule that matches a request applies.
 */
public final class RuleSet {

    private static final Set<String> FIELDS =
            Set.of("name", "match", "per", "token_bucket", "sliding_window", "fixed_window", "shadow", "fail_mode");
    private static final Set<String> PER = Set.of("key", "account", "ip64");
    private static final Map<String, Long> UNITS = Map.of("second", 1L, "minute", 60L, "hour", 3_600L, "day", 86_400L);

    private final List<Rule> rules;

    private RuleSet(List<Rule> rules) {
        this.rules = List.copyOf(rules);
    }

    /** Every rule that applies to this request. */
    public List<Rule> match(Descriptors d) {
        return rules.stream().filter(r -> r.matches(d)).toList();
    }

    public List<Rule> rules() {
        return rules;
    }

    public static RuleSet load(Resource file) {
        try (InputStream in = file.getInputStream()) {
            return parse(new String(in.readAllBytes()));
        } catch (IOException e) {
            throw new IllegalStateException("cannot read rules file " + file, e);
        }
    }

    public static RuleSet parse(String yaml) {
        Object doc = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
        if (!(doc instanceof List<?> items)) throw new IllegalArgumentException("rules file must be a list of rules");
        List<Rule> rules = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (Object item : items) {
            Rule rule = rule(map(item, "rule"));
            if (!names.add(rule.name())) throw new IllegalArgumentException("duplicate rule name " + rule.name());
            rules.add(rule);
        }
        return new RuleSet(rules);
    }

    private static Rule rule(Map<String, Object> m) {
        String name = string(m, "name");
        Set<String> unknown = new HashSet<>(m.keySet());
        unknown.removeAll(FIELDS);
        if (!unknown.isEmpty()) throw invalid(name, "unknown fields " + unknown);

        Map<String, String> match = new LinkedHashMap<>();
        map(m.getOrDefault("match", Map.of()), name + ".match").forEach((k, v) -> match.put(k, String.valueOf(v)));

        String per = string(m, "per");
        if (!PER.contains(per)) throw invalid(name, "per must be one of " + PER);

        List<Limit> limits = new ArrayList<>();
        if (m.containsKey("token_bucket")) {
            Map<String, Object> tb = map(m.get("token_bucket"), name);
            double rate = number(tb, "rate_per_s", name);
            double interval = 1000 / rate;
            if (interval != Math.rint(interval))
                throw invalid(name, "1000 / rate_per_s must be a whole number of milliseconds");
            limits.add(new TokenBucket((long) interval, positive(tb, "burst", name)));
        }
        if (m.containsKey("sliding_window")) {
            Map<String, Object> sw = map(m.get("sliding_window"), name);
            limits.add(new SlidingWindow(positive(sw, "limit", name), positive(sw, "window_s", name)));
        }
        if (m.containsKey("fixed_window")) {
            Map<String, Object> fw = map(m.get("fixed_window"), name);
            Long window = UNITS.get(String.valueOf(fw.get("window")));
            if (window == null) throw invalid(name, "fixed_window.window must be one of " + UNITS.keySet());
            limits.add(new FixedWindow(positive(fw, "limit", name), window));
        }
        if (limits.size() != 1) throw invalid(name, "needs exactly one of token_bucket, sliding_window, fixed_window");

        boolean shadow = Boolean.TRUE.equals(m.get("shadow"));
        Rule.FailMode failMode = Rule.FailMode.valueOf(String.valueOf(m.getOrDefault("fail_mode", "open")).toUpperCase());
        return new Rule(name, Map.copyOf(match), per, limits.getFirst(), shadow, failMode);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o, String what) {
        if (!(o instanceof Map<?, ?>)) throw new IllegalArgumentException(what + ": expected a mapping");
        return (Map<String, Object>) o;
    }

    private static String string(Map<String, Object> m, String field) {
        if (!(m.get(field) instanceof String s) || s.isBlank())
            throw new IllegalArgumentException("rule " + m.get("name") + ": missing " + field);
        return s;
    }

    private static double number(Map<String, Object> m, String field, String rule) {
        if (!(m.get(field) instanceof Number n) || n.doubleValue() <= 0) throw invalid(rule, field + " must be > 0");
        return n.doubleValue();
    }

    private static int positive(Map<String, Object> m, String field, String rule) {
        if (!(m.get(field) instanceof Integer n) || n <= 0) throw invalid(rule, field + " must be a whole number > 0");
        return n;
    }

    private static IllegalArgumentException invalid(String rule, String why) {
        return new IllegalArgumentException("rule " + rule + ": " + why);
    }
}
