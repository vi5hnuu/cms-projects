package com.example.crawler.robots;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A robots.txt file per RFC 9309, as article 290 describes it: the group for our product token
 * (case-insensitive, groups naming it are merged), else the "*" group, else everything is allowed; within the
 * group the longest matching rule wins, Allow wins a tie, "*" matches any characters and a final "$" anchors
 * the end. Lines we don't match on (Sitemap, Crawl-delay) don't end a group.
 */
public final class RobotsRules {
    /** RFC 9309 asks crawlers to parse at least the first 500 KiB. */
    public static final int MAX_BYTES = 500 * 1024;

    private record Rule(boolean allow, String pattern) {}

    private record Group(List<Rule> rules, Duration crawlDelay) {}

    private static final RobotsRules ALLOW_ALL = new RobotsRules(Map.of(), List.of(), false);
    private static final RobotsRules DISALLOW_ALL = new RobotsRules(Map.of(), List.of(), true);

    private final Map<String, Group> groups;      // lowercased user-agent -> its (merged) group
    private final List<String> sitemaps;
    private final boolean disallowAll;

    private RobotsRules(Map<String, Group> groups, List<String> sitemaps, boolean disallowAll) {
        this.groups = groups;
        this.sitemaps = sitemaps;
        this.disallowAll = disallowAll;
    }

    /** 4xx: "unavailable", no rules, everything may be fetched. */
    public static RobotsRules allowAll() {
        return ALLOW_ALL;
    }

    /** 5xx, timeout, network error: "unreachable", assume complete disallow. */
    public static RobotsRules disallowAll() {
        return DISALLOW_ALL;
    }

    /** The rules for an HTTP answer to GET /robots.txt (redirects already followed). */
    public static RobotsRules fromResponse(int status, String body) {
        if (status >= 200 && status < 300) return parse(body);
        // 4xx: "unavailable" (Google treats 429 as unreachable). A 3xx here means more than five redirects,
        // and RFC 9309 lets the crawler treat that as unavailable too.
        if (status >= 300 && status < 500 && status != 429) return allowAll();
        return disallowAll();
    }

    public static RobotsRules parse(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) text = new String(bytes, 0, MAX_BYTES, StandardCharsets.UTF_8);
        Map<String, List<Rule>> rules = new LinkedHashMap<>();
        Map<String, Duration> delays = new LinkedHashMap<>();
        List<String> sitemaps = new ArrayList<>();
        List<String> agents = new ArrayList<>();
        boolean inRules = false;
        for (String raw : text.split("\r\n|\r|\n")) {
            String line = raw.split("#", 2)[0].strip();
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String key = line.substring(0, colon).strip().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).strip();
            switch (key) {
                case "user-agent" -> {
                    if (inRules) {                         // a user-agent after rules starts a new group
                        agents = new ArrayList<>();
                        inRules = false;
                    }
                    agents.add(value.toLowerCase(Locale.ROOT));
                    for (String a : agents) rules.computeIfAbsent(a, k -> new ArrayList<>());
                }
                case "allow", "disallow" -> {
                    if (agents.isEmpty()) continue;
                    inRules = true;
                    if (value.isEmpty()) continue;         // "Disallow:" with no path means nothing
                    Rule rule = new Rule(key.equals("allow"), normalizePercent(value));
                    for (String a : agents) rules.get(a).add(rule);
                }
                case "crawl-delay" -> {                     // not in RFC 9309; we treat it as a ceiling on our rate
                    try {
                        Duration d = Duration.ofMillis(Math.round(Double.parseDouble(value) * 1000));
                        for (String a : agents) delays.put(a, d);
                    } catch (NumberFormatException ignored) {
                        // a malformed value is ignored, like any line we don't understand
                    }
                }
                case "sitemap" -> sitemaps.add(value);
                default -> { }
            }
        }
        Map<String, Group> groups = new LinkedHashMap<>();
        rules.forEach((agent, list) -> groups.put(agent, new Group(List.copyOf(list), delays.get(agent))));
        return new RobotsRules(groups, List.copyOf(sitemaps), false);
    }

    /** May {@code token} fetch {@code pathAndQuery}? */
    public boolean allows(String token, String pathAndQuery) {
        if (pathAndQuery.equals("/robots.txt")) return true;
        if (disallowAll) return false;
        Group group = groupFor(token);
        if (group == null) return true;
        String path = normalizePercent(pathAndQuery);
        Rule best = null;
        for (Rule r : group.rules()) {
            if (!matches(r.pattern(), path)) continue;
            if (best == null || r.pattern().length() > best.pattern().length()
                    || (r.pattern().length() == best.pattern().length() && r.allow() && !best.allow())) {
                best = r;                                   // longer wins; on equal length Allow wins
            }
        }
        return best == null || best.allow();
    }

    /** The Crawl-delay of the group that applies to us, if any. */
    public Optional<Duration> crawlDelay(String token) {
        Group group = groupFor(token);
        return group == null ? Optional.empty() : Optional.ofNullable(group.crawlDelay());
    }

    public List<String> sitemaps() {
        return sitemaps;
    }

    public boolean isDisallowAll() {
        return disallowAll;
    }

    private Group groupFor(String token) {
        Group own = groups.get(token.toLowerCase(Locale.ROOT));
        return own != null ? own : groups.get("*");
    }

    /**
     * Anchored at the start; "*" matches any run of characters; a final "$" means the URL must end there.
     * Iterative (no regular expressions), so a hostile pattern can't make matching slow.
     */
    static boolean matches(String pattern, String path) {
        boolean anchored = pattern.endsWith("$");
        String p = anchored ? pattern.substring(0, pattern.length() - 1) : pattern;
        int pi = 0, si = 0, star = -1, mark = 0;
        while (si < path.length()) {
            if (pi < p.length() && p.charAt(pi) == '*') {
                star = pi++;
                mark = si;
            } else if (pi < p.length() && p.charAt(pi) == path.charAt(si)) {
                pi++;
                si++;
            } else if (pi == p.length() && !anchored) {
                return true;                                // the pattern is a prefix of the path
            } else if (star >= 0) {
                pi = star + 1;
                si = ++mark;
            } else {
                return false;
            }
        }
        while (pi < p.length() && p.charAt(pi) == '*') pi++;
        return pi == p.length();
    }

    private static final Pattern PERCENT = Pattern.compile("%([0-9A-Fa-f]{2})");

    /** RFC 9309 compares "%62" and "b" as equal: decode unreserved characters, uppercase the rest. */
    static String normalizePercent(String s) {
        Matcher m = PERCENT.matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            char ch = (char) Integer.parseInt(m.group(1), 16);
            boolean unreserved = Character.isLetterOrDigit(ch) && ch < 128 || ch == '-' || ch == '.' || ch == '_' || ch == '~';
            m.appendReplacement(out, Matcher.quoteReplacement(unreserved ? String.valueOf(ch) : "%" + m.group(1).toUpperCase(Locale.ROOT)));
        }
        m.appendTail(out);
        return out.toString();
    }
}
