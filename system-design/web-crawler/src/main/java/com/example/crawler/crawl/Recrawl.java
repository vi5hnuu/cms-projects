package com.example.crawler.crawl;

import com.example.crawler.CrawlerProperties;
import java.time.Duration;

/**
 * When to fetch a page again (article 291): each page keeps its own interval, halved when a fetch finds the
 * content changed and doubled when it didn't, between a floor and a ceiling. A small stand-in for estimating
 * each page's change rate from its content-hash history; it converges on pages that change about once per interval.
 */
public class Recrawl {
    private final CrawlerProperties.Revisit r;

    public Recrawl(CrawlerProperties.Revisit revisit) {
        this.r = revisit;
    }

    public Duration first() {
        return r.initial();
    }

    public Duration next(Duration current, boolean changed) {
        Duration d = changed ? current.dividedBy(2) : current.multipliedBy(2);
        if (d.compareTo(r.min()) < 0) return r.min();
        if (d.compareTo(r.max()) > 0) return r.max();
        return d;
    }

    public Duration sitemap() {
        return r.sitemap();
    }

    /** For pages that answered 404/410 or moved for good: recheck rarely (410 even more rarely). */
    public Duration rarely(boolean definitelyGone) {
        return definitelyGone ? r.max().multipliedBy(3) : r.max();
    }
}
