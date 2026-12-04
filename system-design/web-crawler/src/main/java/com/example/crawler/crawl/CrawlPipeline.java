package com.example.crawler.crawl;

import com.example.crawler.CrawlerProperties;
import com.example.crawler.content.PageParser;
import com.example.crawler.content.SimHash;
import com.example.crawler.fetch.FetchResult;
import com.example.crawler.frontier.UrlRecord;
import com.example.crawler.frontier.UrlRecord.Kind;
import com.example.crawler.host.HostState;
import com.example.crawler.host.Hosts;
import com.example.crawler.store.WarcWriter;
import com.example.crawler.store.WarcWriter.WarcRef;
import com.example.crawler.url.Fingerprint;
import com.example.crawler.url.UrlFilter;
import com.example.crawler.url.UrlNormalizer;
import com.example.crawler.url.UrlSeen;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Everything after a fetch (article 290's workflow): store the page or a revisit record, check content-seen
 * (exact and near), extract links, normalize and filter them, run the URL-seen test and the per-host budget,
 * record new URLs, and schedule this URL's next fetch from what happened.
 */
public class CrawlPipeline {

    public enum Admission { ADMITTED, KNOWN, INVALID, FILTERED, TOO_DEEP, OVER_BUDGET, BLOCKED_HOST }

    private final Clock clock;
    private final Hosts hosts;
    private final HostRepository hostRepo;
    private final UrlRepository urls;
    private final ContentIndex contents;
    private final PagesFetched events;
    private final WarcWriter warc;
    private final UrlSeen seen;
    private final UrlFilter filter;
    private final Recrawl recrawl;
    private final CrawlerProperties props;

    public CrawlPipeline(Clock clock, Hosts hosts, HostRepository hostRepo, UrlRepository urls, ContentIndex contents,
                         PagesFetched events, WarcWriter warc, UrlSeen seen, UrlFilter filter, Recrawl recrawl,
                         CrawlerProperties props) {
        this.clock = clock;
        this.hosts = hosts;
        this.hostRepo = hostRepo;
        this.urls = urls;
        this.contents = contents;
        this.events = events;
        this.warc = warc;
        this.seen = seen;
        this.filter = filter;
        this.recrawl = recrawl;
        this.props = props;
    }

    /** Called after the frontier has taken the result (the host's clock is already updated). */
    public void handle(UrlRecord url, FetchResult r) {
        Instant now = clock.instant();
        Set<HostState> touched = new LinkedHashSet<>();
        HostState host = hosts.get(url.host());
        touched.add(host);
        switch (r.outcome()) {
            case ROBOTS -> {                       // the URL itself is back in its queue; robots.txt may list sitemaps
                for (String sitemap : host.robots().sitemaps()) admit(sitemap, Kind.SITEMAP, 0, 0.9, now, touched);
            }
            case DISALLOWED -> urls.reschedule(url.fp(), "disallowed", later(host.robotsExpiresAt(), now));
            case BLOCKED -> urls.reschedule(url.fp(), "blocked", now.plus(Duration.ofDays(1)));
            case SLOW_DOWN, SERVER_ERROR, NETWORK_ERROR -> {
                events.visit(url.url(), now, r.status());
                if (!r.requeue()) urls.reschedule(url.fp(), "error", now.plus(recrawl.first()));
            }
            case NOT_MODIFIED -> {
                Duration revisit = recrawl.next(row(url).revisit(), false);
                events.append(url.url(), now, 304, null, false, null, null, null, false, false, null, null);
                urls.fetched(url.fp(), "not_modified", 304, now, r.etag(), r.lastModified(), null, false, revisit, now.plus(revisit));
            }
            case FETCHED -> fetched(url, r, now, touched);
            case REDIRECTED -> {                    // to another host: its own frontier, robots and clock decide
                boolean permanent = r.status() == 301 || r.status() == 308;
                admit(r.location(), url.kind(), url.depth() + 1, url.priority(), now, touched);
                Duration revisit = permanent ? recrawl.rarely(false) : row(url).revisit();
                events.visit(url.url(), now, r.status());
                urls.fetched(url.fp(), permanent ? "moved" : "redirect", r.status(), now, null, null, null, false, revisit, now.plus(revisit));
            }
            case GONE, CLIENT_ERROR, TOO_MANY_REDIRECTS -> {
                Duration revisit = recrawl.rarely(r.status() == 410);
                events.visit(url.url(), now, r.status());
                urls.fetched(url.fp(), r.outcome() == FetchResult.Outcome.GONE ? "gone" : "error", r.status(), now,
                    null, null, null, false, revisit, now.plus(revisit));
            }
        }
        touched.forEach(hostRepo::save);
    }

    private void fetched(UrlRecord url, FetchResult r, Instant now, Set<HostState> touched) {
        UrlRepository.UrlRow row = row(url);
        String finalUrl = r.finalUri().toString();
        boolean moved = r.redirectStatus() != 0;             // a same-host redirect was followed
        if (moved) admitFetched(finalUrl, url, now, touched);
        if (r.body() == null) {                              // not a type we parse (or empty): record the visit only
            events.visit(finalUrl, now, r.status());
            Duration revisit = recrawl.next(row.revisit(), false);
            urls.fetched(url.fp(), "ok", r.status(), now, r.etag(), r.lastModified(), null, false, revisit, now.plus(revisit));
            return;
        }
        byte[] sha = Fingerprint.sha256(r.body());
        boolean changed = row.contentSha256() != null && !Arrays.equals(row.contentSha256(), sha);
        Duration revisit = row.fetches() == 0 ? row.revisit() : recrawl.next(row.revisit(), changed);
        if (url.kind() == Kind.SITEMAP) {
            sitemap(url, r, now, touched);
            revisit = recrawl.sitemap();
        } else {
            page(url, r, finalUrl, sha, changed, now, touched);
        }
        String state = moved ? (r.redirectStatus() == 301 || r.redirectStatus() == 308 ? "moved" : "redirect") : "ok";
        if (moved && state.equals("moved")) revisit = recrawl.rarely(false);
        urls.fetched(url.fp(), state, r.status(), now, r.etag(), r.lastModified(), sha, changed, revisit, now.plus(revisit));
    }

    private void page(UrlRecord url, FetchResult r, String finalUrl, byte[] sha, boolean changed, Instant now,
                      Set<HostState> touched) {
        Optional<ContentIndex.Stored> copy = contents.exact(sha);
        if (copy.isPresent()) {
            if (copy.get().url().equals(finalUrl)) {          // our own page, unchanged, and the server sent no 304
                WarcRef ref = copy.get().warc();
                events.append(finalUrl, now, r.status(), sha, false, null, null, null, false, r.truncated(), ref, null);
            } else {                                          // exact duplicate: a revisit record, links not extracted
                WarcRef ref = warc.revisit(finalUrl, now, r.status(), sha, copy.get().url());
                events.append(finalUrl, now, r.status(), sha, changed, copy.get().url(), null, null, false, r.truncated(), ref, 0);
            }
            return;
        }
        PageParser.Page page = PageParser.html(r.body(), finalUrl);
        long simhash = SimHash.of(page.text());
        Optional<ContentIndex.Near> near = contents.nearest(simhash, props.nearDuplicateBits());
        WarcRef ref = warc.response(finalUrl, now, r.status(), r.contentType(), r.body(), sha);
        contents.insert(sha, simhash, finalUrl, ref);
        int outlinks = 0;
        if (!page.nofollow()) {
            Set<String> onPage = new HashSet<>();                // a page repeats its own links: check each once
            for (String href : page.links()) {
                Optional<String> link = UrlNormalizer.resolve(URI.create(finalUrl), href);
                if (link.isEmpty() || !onPage.add(link.get())) continue;
                outlinks++;
                admit(link.get(), Kind.PAGE, url.depth() + 1, url.priority() * 0.9, now, touched);
            }
        }
        events.append(finalUrl, now, r.status(), sha, changed, null,
            near.map(ContentIndex.Near::url).orElse(null), near.map(ContentIndex.Near::distance).orElse(null),
            page.noindex(), r.truncated(), ref, outlinks);
    }

    private void sitemap(UrlRecord url, FetchResult r, Instant now, Set<HostState> touched) {
        PageParser.Sitemap sm = PageParser.sitemap(r.body());
        for (String child : sm.sitemaps()) admit(child, Kind.SITEMAP, url.depth(), url.priority(), now, touched);
        for (PageParser.SitemapEntry e : sm.urls()) {
            Optional<String> n = UrlNormalizer.normalize(e.loc());
            if (n.isEmpty() || !UrlRecord.hostOf(URI.create(n.get())).equals(url.host())) continue;  // own host only
            long fp = Fingerprint.of(n.get());
            if (!seen.contains(fp)) {
                admit(n.get(), Kind.PAGE, 1, 0.9, now, touched);
                continue;
            }
            // A trustworthy lastmod turns guessing into knowing: a page changed since our last fetch is due now.
            urls.find(fp).ifPresent(known -> {
                if (e.lastmod() != null && known.lastFetchedAt() != null && e.lastmod().isAfter(known.lastFetchedAt())) {
                    urls.hint(fp, 0.9, now);
                }
            });
        }
        events.append(url.url(), now, r.status(), null, null, null, null, null, false, r.truncated(), null, sm.urls().size());
    }

    /** A same-host redirect was followed: the target is now known and was just fetched. */
    private void admitFetched(String finalUrl, UrlRecord from, Instant now, Set<HostState> touched) {
        Optional<String> n = UrlNormalizer.normalize(finalUrl);
        if (n.isEmpty()) return;
        long fp = Fingerprint.of(n.get());
        if (seen.contains(fp)) return;
        if (admit(n.get(), from.kind(), from.depth(), from.priority(), now.plus(recrawl.first()), touched) == Admission.ADMITTED) {
            urls.reschedule(fp, "ok", now.plus(recrawl.first()));
        }
    }

    /**
     * The path of every discovered URL: normalize, filter, URL-seen, per-host budget, then record it as due.
     * Seeds, links, redirect targets and sitemap entries all come through here.
     */
    public Admission admit(String rawUrl, Kind kind, int depth, double priority, Instant due, Set<HostState> touched) {
        Optional<String> n = UrlNormalizer.normalize(rawUrl);
        if (n.isEmpty()) return Admission.INVALID;
        if (filter.check(n.get()).isPresent()) return Admission.FILTERED;
        if (depth > props.maxDepth()) return Admission.TOO_DEEP;
        long fp = Fingerprint.of(n.get());
        if (seen.contains(fp)) return Admission.KNOWN;
        UrlRecord record = UrlRecord.of(fp, n.get(), kind, depth, priority);
        HostState host = hosts.get(record.host());
        if (host.blocked()) return Admission.BLOCKED_HOST;
        synchronized (this) {
            if (seen.contains(fp)) return Admission.KNOWN;
            if (!host.spendBudget(props.hostUrlBudget())) return Admission.OVER_BUDGET;   // a trap can't spend more
            seen.add(fp);
        }
        touched.add(host);
        hostRepo.save(host);                                  // the URL row references its host
        urls.insertNew(record, due, kind == Kind.SITEMAP ? recrawl.sitemap() : recrawl.first());
        return Admission.ADMITTED;
    }

    private UrlRepository.UrlRow row(UrlRecord url) {
        return urls.find(url.fp()).orElseThrow();
    }

    private static Instant later(Instant t, Instant now) {
        return t == null || t.isBefore(now) ? now.plus(Duration.ofHours(1)) : t;
    }
}
