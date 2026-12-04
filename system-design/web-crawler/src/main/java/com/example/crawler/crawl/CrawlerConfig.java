package com.example.crawler.crawl;

import com.example.crawler.CrawlerProperties;
import com.example.crawler.fetch.FetchResults;
import com.example.crawler.fetch.Fetcher;
import com.example.crawler.frontier.Frontier;
import com.example.crawler.frontier.Politeness;
import com.example.crawler.host.Hosts;
import com.example.crawler.store.WarcWriter;
import com.example.crawler.url.UrlFilter;
import com.example.crawler.url.UrlSeen;
import java.net.http.HttpClient;
import java.time.Clock;
import java.util.random.RandomGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Wires the crawler's parts; each is a plain class, so tests can also assemble them by hand. */
@Configuration(proxyBeanMethods = false)
public class CrawlerConfig {

    @Bean Hosts hosts(CrawlerProperties p, Clock clock) { return new Hosts(p, clock); }
    @Bean UrlSeen urlSeen() { return new UrlSeen(); }
    @Bean UrlFilter urlFilter(CrawlerProperties p) { return new UrlFilter(p.maxUrlLength(), p.maxPathSegments()); }
    @Bean Recrawl recrawl(CrawlerProperties p) { return new Recrawl(p.revisit()); }
    @Bean WarcWriter warcWriter(CrawlerProperties p) { return new WarcWriter(p.dataDir().resolve("warc")); }
    @Bean HostRepository hostRepository(JdbcClient db) { return new HostRepository(db); }
    @Bean UrlRepository urlRepository(JdbcClient db) { return new UrlRepository(db); }
    @Bean ContentIndex contentIndex(JdbcClient db) { return new ContentIndex(db); }
    @Bean PagesFetched pagesFetched(JdbcClient db) { return new PagesFetched(db); }

    @Bean
    Politeness politeness(CrawlerProperties p) {
        return new Politeness(p.politeness(), Fetcher.TOKEN, RandomGenerator.getDefault());
    }

    @Bean
    Frontier frontier(Clock clock, Hosts hosts, Politeness politeness) {
        return new Frontier(clock, hosts, politeness);
    }

    @Bean
    Fetcher fetcher(CrawlerProperties p, Hosts hosts, Clock clock) {
        return new Fetcher(Fetcher.httpClient(p.httpProxy(), HttpClient.Redirect.NEVER),
            Fetcher.httpClient(p.httpProxy(), HttpClient.Redirect.NORMAL), hosts,
            new FetchResults(clock, Fetcher.TIMEOUT), clock, p.robotsTtl(), p.robotsRetry());
    }

    @Bean
    CrawlPipeline crawlPipeline(Clock clock, Hosts hosts, HostRepository hostRepo, UrlRepository urls, ContentIndex contents,
                                PagesFetched events, WarcWriter warc, UrlSeen seen, UrlFilter filter, Recrawl recrawl,
                                CrawlerProperties p) {
        return new CrawlPipeline(clock, hosts, hostRepo, urls, contents, events, warc, seen, filter, recrawl, p);
    }

    @Bean
    FrontierLoader frontierLoader(UrlRepository urls, Frontier frontier, Clock clock, CrawlerProperties p) {
        return new FrontierLoader(urls, frontier, clock, p.frontierCapacity());
    }

    @Bean
    CrawlLoop crawlLoop(Frontier frontier, Fetcher fetcher, CrawlPipeline pipeline, FrontierLoader loader, CrawlerProperties p) {
        return new CrawlLoop(frontier, fetcher, pipeline::handle, loader::load, p.fetchSlots(), p.loaderInterval());
    }
}
