package com.example.crawler;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.crawler.fetch.Fetcher;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Article 290's fetch rules: redirects by host, a size cap after decompression, status codes driving the record. */
class FetchRulesIT extends ItBase {

    @Test
    void sameHostRedirectsAreFollowedAtOnceOtherHostsGoThroughTheirOwnFrontier() {
        seed("http://docs.example.com/guide", "http://docs.example.com/to-blog");
        driver.crawlFor(Duration.ofHours(1));

        List<String> docs = targets("docs.example.com");
        assertThat(docs.get(docs.indexOf("/guide") + 1)).isEqualTo("/guide/install");      // followed inline
        assertThat(urlRecord("http://docs.example.com/guide").get("state").asString()).isEqualTo("moved");
        assertThat(urlRecord("http://docs.example.com/guide/install").get("state").asString()).isEqualTo("ok");
        // /to-blog answers 302 to blog.example.org: not fetched inline, but after the blog's own robots.txt
        assertThat(urlRecord("http://docs.example.com/to-blog").get("state").asString()).isEqualTo("redirect");
        assertThat(targets("blog.example.org")).first().isEqualTo("/robots.txt");
        assertThat(targets("blog.example.org")).contains("/posts/focaccia");
    }

    @Test
    void aCompressionBombIsCutAtFiveMegabytesAfterDecompression() {
        seed("http://docs.example.com/huge");
        driver.crawlFor(Duration.ofHours(1));
        JsonNode e = event("http://docs.example.com/huge");
        assertThat(e.get("status").asInt()).isEqualTo(200);
        assertThat(e.get("truncated").asBoolean()).isTrue();
        long stored = db.sql("SELECT warc_length FROM contents WHERE url = 'http://docs.example.com/huge'").query(Long.class).single();
        assertThat(stored).isLessThan(Fetcher.MAX_BODY_BYTES);         // the 5 MB that were kept, gzipped again
    }

    @Test
    void goneAndMissingPagesAreRecheckedRarely() {
        seed("http://news.example.com/gone", "http://news.example.com/missing");
        driver.crawlFor(Duration.ofHours(1));
        JsonNode gone = urlRecord("http://news.example.com/gone");
        JsonNode missing = urlRecord("http://news.example.com/missing");
        assertThat(gone.get("state").asString()).isEqualTo("gone");
        assertThat(gone.get("last_status").asInt()).isEqualTo(410);
        assertThat(missing.get("last_status").asInt()).isEqualTo(404);
        assertThat(gone.get("revisit_seconds").asLong()).isGreaterThan(missing.get("revisit_seconds").asLong());
        assertThat(missing.get("revisit_seconds").asLong()).isEqualTo(Duration.ofDays(30).toSeconds());
    }
}
