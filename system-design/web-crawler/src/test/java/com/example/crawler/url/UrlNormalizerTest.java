package com.example.crawler.url;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Article 290's normalization program, in Java: same normalized URLs, same 64-bit fingerprints. */
class UrlNormalizerTest {

    static String line(String raw) {
        String n = UrlNormalizer.normalize(raw).orElseThrow();
        return Fingerprint.hex(Fingerprint.of(n)) + "  " + n;
    }

    @Test
    void theArticlesSpellingsGiveTheArticlesFingerprints() {
        assertThat(line("HTTPS://News.Example.com:443/world/../world/storm-update?utm_source=feed#comments"))
            .isEqualTo("f85744b1fe3ecd74  https://news.example.com/world/storm-update");
        assertThat(line("https://news.example.com/world/%73torm-update"))
            .isEqualTo("f85744b1fe3ecd74  https://news.example.com/world/storm-update");
        assertThat(line("https://news.example.com/world/storm-update?sessionid=8f3a"))
            .isEqualTo("f85744b1fe3ecd74  https://news.example.com/world/storm-update");
        assertThat(line("https://news.example.com/world/Storm-Update"))
            .isEqualTo("35aeec850413f520  https://news.example.com/world/Storm-Update");
        assertThat(line("http://news.example.com/world/storm-update"))
            .isEqualTo("ffec150a1a9fcdfe  http://news.example.com/world/storm-update");
        assertThat(line("https://news.example.com/search?q=rye&page=2"))
            .isEqualTo("3f19e892e96d3eab  https://news.example.com/search?page=2&q=rye");
        assertThat(line("https://news.example.com/search?page=2&q=rye"))
            .isEqualTo("3f19e892e96d3eab  https://news.example.com/search?page=2&q=rye");
        // The article's try-it: a trailing slash is a different URL (a policy choice).
        assertThat(line("https://news.example.com/world/storm-update/"))
            .isEqualTo("4ae062000576c504  https://news.example.com/world/storm-update/");
    }

    @Test
    void relativeLinksAreResolvedAgainstThePageFirst() {
        URI page = URI.create("http://news.example.com/world/storm-update");
        assertThat(UrlNormalizer.resolve(page, "../archive/2019/05#top")).hasValue("http://news.example.com/archive/2019/05");
        assertThat(UrlNormalizer.resolve(page, "markets?utm_campaign=x&b=2&a=1")).hasValue("http://news.example.com/world/markets?a=1&b=2");
        assertThat(UrlNormalizer.resolve(page, "//News.Example.com:80/")).hasValue("http://news.example.com/");
        assertThat(UrlNormalizer.resolve(page, "mailto:desk@news.example.com")).isEmpty();
        assertThat(UrlNormalizer.resolve(page, "javascript:void(0)")).isEmpty();
        assertThat(UrlNormalizer.resolve(page, "http://bad host/")).isEmpty();
    }

    @Test
    void percentEncodingIsNormalizedNotDecodedBlindly() {
        assertThat(UrlNormalizer.normalize("http://a.example/x%2fy%7e")).hasValue("http://a.example/x%2Fy~");
    }

    @Test
    void theFilterDropsWhatWeNeverFetch() {
        UrlFilter f = new UrlFilter(2000, 12);
        assertThat(f.check("http://a.example/page")).isEmpty();
        assertThat(f.check("http://a.example/photo.JPG")).hasValue(UrlFilter.Reject.FILE_TYPE);
        assertThat(f.check("http://a.example/files/menu.pdf")).hasValue(UrlFilter.Reject.FILE_TYPE);
        assertThat(f.check("http://a.example/" + "x".repeat(2000))).hasValue(UrlFilter.Reject.TOO_LONG);
        assertThat(f.check("http://a.example/loop/a/b/a/b/")).isEmpty();
        assertThat(f.check("http://a.example/loop/a/b/a/b/a/b/")).hasValue(UrlFilter.Reject.REPEATED_SEGMENTS);
        assertThat(f.check("http://a.example/1/2/3/4/5/6/7/8/9/10/11/12/13")).hasValue(UrlFilter.Reject.TOO_DEEP);
    }

    @Test
    void theSeenSetIsExact() {
        UrlSeen seen = new UrlSeen();
        long fp = Fingerprint.of(UrlNormalizer.normalize("https://news.example.com/world/storm-update").orElseThrow());
        assertThat(seen.add(fp)).isTrue();
        assertThat(seen.add(Fingerprint.of(UrlNormalizer.normalize("HTTPS://NEWS.example.com/world/storm-update#x").orElseThrow()))).isFalse();
        assertThat(seen.contains(Fingerprint.of("https://news.example.com/world/storm-update/"))).isFalse();
        assertThat(Optional.of(seen.size())).hasValue(1);
    }
}
