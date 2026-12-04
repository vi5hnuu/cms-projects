package com.example.crawler.robots;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** RFC 9309 matching, checked against the ten rows of article 290's robots.txt program and its try-its. */
class RobotsRulesTest {
    static final String BLOG = """
        # robots.txt for blog.example.org
        User-agent: *
        Disallow: /drafts/
        Allow: /drafts/published-
        Disallow: /*?sessionid=

        User-agent: ExampleCrawler
        User-agent: OtherBot
        Disallow: /search
        Disallow: /tag/
        Allow: /tag/bread$
        Disallow: /*.pdf$

        Sitemap: https://blog.example.org/sitemap.xml
        """;

    static final String[][] ROWS = {
        {"ExampleCrawler", "/posts/sourdough"}, {"ExampleCrawler", "/tag/bread"},
        {"ExampleCrawler", "/tag/bread?page=2"}, {"ExampleCrawler", "/search?q=rye"},
        {"ExampleCrawler", "/files/menu.pdf"}, {"ExampleCrawler", "/files/menu.pdf?v=2"},
        {"examplecrawler", "/drafts/new-post"}, {"SomeOtherBot", "/drafts/new-post"},
        {"SomeOtherBot", "/drafts/published-rye"}, {"SomeOtherBot", "/posts/a?sessionid=9"}};

    static List<Boolean> run(RobotsRules rules) {
        List<Boolean> out = new ArrayList<>();
        for (String[] row : ROWS) out.add(rules.allows(row[0], row[1]));
        return out;
    }

    @Test
    void theArticlesTenRows() {
        assertThat(run(RobotsRules.parse(BLOG)))
            .containsExactly(true, true, false, false, false, true, true, false, true, false);
    }

    @Test
    void tryIt_disallowEverythingForUs_onlyTheLongerAllowSurvives() {
        RobotsRules rules = RobotsRules.parse(BLOG.replace("Disallow: /*.pdf$", "Disallow: /*.pdf$\nDisallow: /"));
        assertThat(run(rules).subList(0, 7)).containsExactly(false, true, false, false, false, false, false);
    }

    @Test
    void tryIt_withoutOurGroupWeFallBackToStar() {
        RobotsRules rules = RobotsRules.parse(BLOG.replace("User-agent: ExampleCrawler\n", ""));
        assertThat(rules.allows("ExampleCrawler", "/search?q=rye")).isTrue();
        assertThat(rules.allows("ExampleCrawler", "/files/menu.pdf")).isTrue();
        assertThat(rules.allows("ExampleCrawler", "/drafts/new-post")).isFalse();
    }

    @Test
    void theHttpStatusDecidesBeforeAnyRule() {
        assertThat(RobotsRules.fromResponse(404, "").allows("ExampleCrawler", "/anything")).isTrue();     // no rules
        assertThat(RobotsRules.fromResponse(410, "").allows("ExampleCrawler", "/anything")).isTrue();
        assertThat(RobotsRules.fromResponse(503, "").allows("ExampleCrawler", "/anything")).isFalse();    // unreachable
        assertThat(RobotsRules.fromResponse(500, "").allows("ExampleCrawler", "/")).isFalse();
        assertThat(RobotsRules.fromResponse(429, "").allows("ExampleCrawler", "/")).isFalse();
        assertThat(RobotsRules.fromResponse(200, "User-agent: *\nDisallow: /").allows("ExampleCrawler", "/x")).isFalse();
        assertThat(RobotsRules.disallowAll().allows("ExampleCrawler", "/robots.txt")).isTrue();
    }

    @Test
    void emptyDisallowMeansNothingAndUnknownLinesDontEndAGroup() {
        RobotsRules rules = RobotsRules.parse("""
            User-agent: ExampleCrawler
            Crawl-delay: 3
            Disallow:
            Sitemap: http://news.example.com/sitemap.xml
            Disallow: /private/
            """);
        assertThat(rules.allows("ExampleCrawler", "/")).isTrue();
        assertThat(rules.allows("ExampleCrawler", "/private/x")).isFalse();
        assertThat(rules.crawlDelay("ExampleCrawler")).hasValue(Duration.ofSeconds(3));
        assertThat(rules.crawlDelay("OtherBot")).isEmpty();
        assertThat(rules.sitemaps()).containsExactly("http://news.example.com/sitemap.xml");
    }

    @Test
    void percentEncodedUnreservedCharactersMatchTheirPlainForm() {
        RobotsRules rules = RobotsRules.parse("User-agent: *\nDisallow: /%62log/\n");
        assertThat(rules.allows("ExampleCrawler", "/blog/post")).isFalse();
        assertThat(rules.allows("ExampleCrawler", "/%62log/post")).isFalse();
    }

    @Test
    void ahostilePatternCantMakeMatchingSlow() {
        RobotsRules rules = RobotsRules.parse("User-agent: *\nDisallow: /*a*a*a*a*a*a*a*a*a*a*b$\n");
        long start = System.nanoTime();
        assertThat(rules.allows("ExampleCrawler", "/" + "a".repeat(20_000))).isTrue();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
    }
}
