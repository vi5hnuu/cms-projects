package com.example.crawler;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.crawler.crawl.CrawlLoop;
import com.example.crawler.crawl.UrlRepository;
import com.example.crawler.frontier.Frontier;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * A crawler process dies in the middle of a crawl, with URLs waiting in its in-memory frontier. A new process on
 * the same database rebuilds its state and finishes the crawl without fetching any finished page again, without
 * refetching robots.txt, and without breaking a host's politeness gap across the restart.
 */
class CrashResumeIT {
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");
    static final GenericContainer<?> WEB = SyntheticWeb.container();
    static final TestClock CLOCK = new TestClock();

    /**
     * A plain SpringApplication run has no test-class filter, so component scanning would also find the test
     * configuration of the other integration tests (and start more containers). Keep it out.
     */
    static class SkipTestConfiguration extends TypeExcludeFilter {
        @Override
        public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
            return reader.getAnnotationMetadata().hasAnnotation(TestConfiguration.class.getName());
        }
    }

    @BeforeAll
    static void start() {
        POSTGRES.start();
        WEB.start();
    }

    @AfterAll
    static void stop() {
        WEB.stop();
        POSTGRES.stop();
    }

    static ConfigurableApplicationContext crawlerProcess() {
        return new SpringApplicationBuilder(CrawlerApplication.class)
            .initializers(ctx -> {
                ctx.getBeanFactory().registerSingleton("skipTestConfiguration", new SkipTestConfiguration());
                ((GenericApplicationContext) ctx).registerBean("testClock", TestClock.class, () -> CLOCK, bd -> bd.setPrimary(true));
            })
            .profiles("test")
            .run("--server.port=0",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--crawler.http-proxy=" + SyntheticWeb.proxy(WEB),
                "--crawler.data-dir=target/it-data-crash");
    }

    static CrawlDriver driver(ConfigurableApplicationContext ctx) {
        return new CrawlDriver(ctx.getBean(CrawlLoop.class), ctx.getBean(Frontier.class), ctx.getBean(UrlRepository.class), CLOCK);
    }

    @Test
    void aNewProcessFinishesTheCrawlWithoutRefetching() {
        SyntheticWeb.Client web = new SyntheticWeb.Client(WEB);
        web.reset();

        ConfigurableApplicationContext first = crawlerProcess();
        first.getBean(com.example.crawler.api.ControlController.class)
            .seeds(new com.example.crawler.api.ControlController.UrlList(List.of("http://news.example.com/", "http://blog.example.org/")));
        driver(first).crawlFor(Duration.ofSeconds(12));                         // a few pages per host, then the crash
        JdbcClient db = first.getBean(JdbcClient.class);
        int inMemory = db.sql("SELECT count(*) FROM urls WHERE in_frontier").query(Integer.class).single();
        int before = web.log().size();
        Instant lastNewsBefore = lastNewsRequest(db);
        first.close();                                                          // everything in memory is gone
        assertThat(inMemory).as("URLs that were waiting in the dead process's frontier").isGreaterThan(5);

        ConfigurableApplicationContext second = crawlerProcess();
        driver(second).crawlFor(Duration.ofMinutes(50));                       // less than an hour: no sitemap refetch
        JdbcClient db2 = second.getBean(JdbcClient.class);
        Instant firstNewsAfter = db2.sql("SELECT min(fetched_at) FROM pages_fetched WHERE url LIKE 'http://news.example.com/%' AND fetched_at > :t")
            .param("t", java.sql.Timestamp.from(lastNewsBefore)).query(java.sql.Timestamp.class).single().toInstant();
        second.close();

        assertThat(web.log().size()).isGreaterThan(before);                     // the crawl went on
        Map<String, Long> requests = web.log().stream()
            .filter(h -> h.host().equals("news.example.com") || h.host().equals("blog.example.org"))
            .collect(Collectors.groupingBy(h -> h.host() + h.target(), Collectors.counting()));
        assertThat(requests).allSatisfy((target, n) -> assertThat(n).as(target).isEqualTo(1L));   // robots.txt included
        assertThat(requests).containsKeys("news.example.com/world/storm-update", "blog.example.org/posts/focaccia",
            "news.example.com/archive/2019/05");
        assertThat(Duration.between(lastNewsBefore, firstNewsAfter)).isGreaterThanOrEqualTo(Duration.ofSeconds(3));  // Crawl-delay kept
    }

    static Instant lastNewsRequest(JdbcClient db) {
        return db.sql("SELECT max(fetched_at) FROM pages_fetched WHERE url LIKE 'http://news.example.com/%'")
            .query(java.sql.Timestamp.class).single().toInstant();
    }
}
