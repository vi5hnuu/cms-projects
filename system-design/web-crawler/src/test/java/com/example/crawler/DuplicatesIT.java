package com.example.crawler;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.crawler.store.WarcWriter;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** One page, many spellings: fetched once. One body, many URLs: stored once. Near copies: found by SimHash. */
class DuplicatesIT extends ItBase {
    @Autowired WarcWriter warc;

    @Test
    void fiveSpellingsOfOneUrlAreFetchedOnce() {
        seed("http://news.example.com/");
        driver.crawlFor(Duration.ofHours(2));

        // The home page links /world/storm-update five ways (utm, fragment, ../ and %73, case and :80, sessionid).
        assertThat(targets("news.example.com")).filteredOn("/world/storm-update"::equals).hasSize(1);
        assertThat(db.sql("SELECT count(*) FROM urls WHERE url LIKE '%storm-update%'").query(Integer.class).single()).isEqualTo(1);
        assertThat(targets("news.example.com")).doesNotContain("/photos/storm.jpg");     // a file type we don't parse
    }

    @Test
    void anExactCopyIsStoredOnceAndItsLinksAreNotFollowed() {
        seed("http://blog.example.org/");
        driver.crawlFor(Duration.ofHours(2));

        JsonNode copy = event("http://mirror.example.org/copy/sourdough");
        assertThat(copy.get("duplicate_of").asString()).isEqualTo("http://blog.example.org/posts/sourdough");
        String record = warc.read(new WarcWriter.WarcRef(copy.get("warc").get("file").asString(),
            copy.get("warc").get("offset").asLong(), copy.get("warc").get("length").asLong()));
        assertThat(record).contains("WARC-Type: revisit", "WARC-Refers-To-Target-URI: http://blog.example.org/posts/sourdough")
            .doesNotContain("Rye sourdough needs");
        // The original links /about; on the mirror the same link would be mirror.example.org/about: never extracted.
        assertThat(targets("blog.example.org")).contains("/about");
        assertThat(targets("mirror.example.org")).doesNotContain("/about");
        assertThat(db.sql("SELECT count(*) FROM contents WHERE url LIKE '%sourdough'").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void nearCopiesAreFoundBySimHashWithinThreeBits() {
        seed("http://blog.example.org/");
        driver.crawlFor(Duration.ofHours(2));

        JsonNode newTime = event("http://mirror.example.org/copy/sourdough-new-time");   // only the footer's time differs
        assertThat(newTime.get("near_duplicate_of").asString()).isEqualTo("http://blog.example.org/posts/sourdough");
        assertThat(newTime.get("near_distance").asInt()).isEqualTo(3);                    // article 290's table: 3 bits
        assertThat(newTime.get("duplicate_of")).isNull();                                 // a different SHA-256
        JsonNode farm = event("http://mirror.example.org/copy/sourdough-farm");           // 6 bits: not within 3
        assertThat(farm.get("near_duplicate_of")).isNull();
        assertThat(event("http://blog.example.org/posts/focaccia").get("near_duplicate_of")).isNull();
    }
}
