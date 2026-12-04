package com.example.crawler.crawl;

import com.example.crawler.CrawlerProperties;
import com.example.crawler.frontier.Frontier;
import com.example.crawler.host.Hosts;
import com.example.crawler.url.UrlSeen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Startup after a restart or a crash: rebuild the in-memory state from PostgreSQL (host clocks and cached
 * robots.txt, the URL-seen set) and put every URL that was in the old process's memory back on disk, so it is
 * fetched once more only if it was never finished. Then start the crawl unless the tests drive it.
 */
@Component
public class CrawlerLifecycle implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(CrawlerLifecycle.class);

    private final Hosts hosts;
    private final HostRepository hostRepo;
    private final UrlRepository urls;
    private final UrlSeen seen;
    private final Frontier frontier;
    private final CrawlLoop loop;
    private final CrawlerProperties props;
    private volatile boolean running;

    public CrawlerLifecycle(Hosts hosts, HostRepository hostRepo, UrlRepository urls, UrlSeen seen, Frontier frontier,
                            CrawlLoop loop, CrawlerProperties props) {
        this.hosts = hosts;
        this.hostRepo = hostRepo;
        this.urls = urls;
        this.seen = seen;
        this.frontier = frontier;
        this.loop = loop;
        this.props = props;
    }

    /** Rebuilds memory from the database. Also used by tests to start from a clean slate after truncating. */
    public void recover() {
        frontier.clear();
        hosts.clear();
        seen.clear();
        hostRepo.loadAll().forEach(hosts::put);
        seen.addAll(urls.fingerprints());
        int released = urls.releaseAll();
        log.info("recovered {} hosts, {} known URLs, {} URLs back from the previous frontier",
            hosts.all().size(), seen.size(), released);
    }

    @Override
    public void start() {
        recover();
        if (props.autostart()) loop.start();
        running = true;
    }

    @Override
    public void stop() {
        loop.stop();
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
