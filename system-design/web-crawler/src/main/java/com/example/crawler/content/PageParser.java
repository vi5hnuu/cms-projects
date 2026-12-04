package com.example.crawler.content;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

/** HTML and sitemap parsing: the parser box of article 290's design. */
public final class PageParser {
    private PageParser() {}

    /**
     * What the crawler keeps from a page: its main text (for SimHash), its links, its rel=canonical hint and
     * the meta robots directives (not part of RFC 9309, but honored: nofollow links aren't followed).
     */
    public record Page(String text, List<String> links, String canonical, boolean noindex, boolean nofollow) {}

    public record SitemapEntry(String loc, Instant lastmod) {}

    /** A sitemap's page entries, plus child sitemaps if it is a sitemap index. */
    public record Sitemap(List<SitemapEntry> urls, List<String> sitemaps) {}

    /** Sitemaps hold at most 50,000 URLs per file. */
    public static final int MAX_SITEMAP_URLS = 50_000;

    public static Page html(byte[] body, String baseUri) {
        Document doc;
        try {
            doc = Jsoup.parse(new ByteArrayInputStream(body), null, baseUri);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Element main = doc.selectFirst("main");
        String text = main != null ? main.text() : doc.body().text();       // navigation outside <main> is boilerplate
        List<String> links = new ArrayList<>();
        for (Element a : doc.select("a[href]")) links.add(a.attr("href"));
        Element canonical = doc.selectFirst("link[rel=canonical][href]");
        String robots = doc.select("meta[name=robots]").eachAttr("content").toString().toLowerCase(Locale.ROOT);
        return new Page(text, links, canonical == null ? null : canonical.attr("href"),
            robots.contains("noindex"), robots.contains("nofollow"));
    }

    public static Sitemap sitemap(byte[] body) {
        Document doc;
        try {
            doc = Jsoup.parse(new ByteArrayInputStream(body), "UTF-8", "", Parser.xmlParser());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<SitemapEntry> urls = new ArrayList<>();
        for (Element u : doc.select("urlset > url")) {
            if (urls.size() == MAX_SITEMAP_URLS) break;
            Element loc = u.selectFirst("loc");
            Element lastmod = u.selectFirst("lastmod");
            if (loc != null) urls.add(new SitemapEntry(loc.text().strip(), lastmod == null ? null : date(lastmod.text().strip())));
        }
        List<String> children = doc.select("sitemapindex > sitemap > loc").eachText();
        return new Sitemap(urls, children);
    }

    /** W3C datetime: a date, or a date and time with an offset. */
    static Instant date(String s) {
        try {
            return OffsetDateTime.parse(s).toInstant();
        } catch (DateTimeParseException e) {
            try {
                return Instant.parse(s);
            } catch (DateTimeParseException e2) {
                try {
                    return LocalDate.parse(s).atStartOfDay(ZoneOffset.UTC).toInstant();
                } catch (DateTimeParseException e3) {
                    return null;
                }
            }
        }
    }
}
