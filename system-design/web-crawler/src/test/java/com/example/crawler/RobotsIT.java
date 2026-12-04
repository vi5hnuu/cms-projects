package com.example.crawler;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.crawler.fetch.Fetcher;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** robots.txt is obeyed (article 290's matcher on the live file), answered 503 means "fetch nothing", cached 24 h. */
class RobotsIT extends ItBase {

    @Test
    void disallowedUrlsAreNeverRequested() {
        seed("http://news.example.com/", "http://blog.example.org/");
        driver.crawlFor(Duration.ofHours(2));

        assertThat(targets("blog.example.org"))
            .contains("/posts/sourdough", "/tag/bread", "/drafts/new-post")       // our own group: the * rules don't apply
            .doesNotContain("/search?q=rye", "/tag/bread?page=2", "/files/menu.pdf");
        assertThat(targets("news.example.com")).contains("/world/storm-update").doesNotContain("/private/staff-notes");
        // robots.txt is the first request to every host, and every request says who we are
        for (String h : List.of("news.example.com", "blog.example.org", "docs.example.com", "mirror.example.org")) {
            assertThat(targets(h)).as(h).first().isEqualTo("/robots.txt");
        }
        assertThat(web.log()).allSatisfy(hit -> assertThat(hit.userAgent()).isEqualTo(Fetcher.USER_AGENT));
        assertThat(urlRecord("http://blog.example.org/search?q=rye").get("state").asString()).isEqualTo("disallowed");
    }

    @Test
    void robotsAnswering503MeansNothingIsFetched() {
        seed("http://shop.example.net/deals");
        driver.crawlFor(Duration.ofHours(3));

        List<String> shop = targets("shop.example.net");
        assertThat(shop).hasSizeGreaterThanOrEqualTo(3).containsOnly("/robots.txt");   // retried every hour, nothing else
        assertThat(host("shop.example.net").get("robots").get("status").asInt()).isEqualTo(503);
        assertThat(urlRecord("http://shop.example.net/deals").get("state").asString()).isEqualTo("disallowed");
    }

    @Test
    void robotsIsCachedForADayThenFetchedAgainBeforeTheNextPage() {
        seed("http://blog.example.org/");
        driver.crawlFor(Duration.ofHours(2));
        assertThat(targets("blog.example.org")).filteredOn("/robots.txt"::equals).hasSize(1);  // sitemap refetched hourly, robots not

        driver.crawlFor(Duration.ofDays(1));                                      // pages fall due again after a day
        List<String> blog = targets("blog.example.org");
        assertThat(blog).filteredOn("/robots.txt"::equals).hasSize(2);
        int second = blog.lastIndexOf("/robots.txt");
        assertThat(blog.subList(0, second)).filteredOn(t -> t.startsWith("/posts/")).hasSize(2);
        assertThat(blog.subList(second, blog.size())).filteredOn(t -> t.startsWith("/posts/")).isNotEmpty();
    }
}
