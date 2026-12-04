package com.example.crawler.crawl;

import com.example.crawler.fetch.FetchResult;
import com.example.crawler.fetch.Fetcher;
import com.example.crawler.frontier.Frontier;
import com.example.crawler.frontier.UrlRecord;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Drives the crawl: a free fetch slot takes the next URL from the frontier, fetches it asynchronously, and when
 * the fetch ends the frontier reschedules the host and the pipeline handles the result.
 * {@link #start()} runs that continuously (the app); {@link #runReady()} does one deterministic pass at the
 * clock's current time (the tests, which move the clock themselves).
 */
public class CrawlLoop {
    private static final Logger log = LoggerFactory.getLogger(CrawlLoop.class);

    private final Frontier frontier;
    private final Fetcher fetcher;
    private final BiConsumer<UrlRecord, FetchResult> handler;
    private final Runnable loader;
    private final int slots;
    private final Duration loaderInterval;
    private volatile Thread dispatcher;
    private ScheduledExecutorService loaderTimer;

    public CrawlLoop(Frontier frontier, Fetcher fetcher, BiConsumer<UrlRecord, FetchResult> handler, Runnable loader,
                     int slots, Duration loaderInterval) {
        this.frontier = frontier;
        this.fetcher = fetcher;
        this.handler = handler;
        this.loader = loader;
        this.slots = slots;
        this.loaderInterval = loaderInterval;
    }

    public synchronized void start() {
        if (dispatcher != null) return;
        Semaphore free = new Semaphore(slots);
        loaderTimer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("frontier-loader").factory());
        loaderTimer.scheduleWithFixedDelay(this::loadQuietly, 0, loaderInterval.toMillis(), TimeUnit.MILLISECONDS);
        dispatcher = Thread.ofPlatform().name("crawl-dispatcher").start(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    free.acquire();                                     // a free fetch slot first,
                    UrlRecord url = frontier.next();                    // then the host that may be asked soonest
                    fetcher.fetch(url).whenComplete((r, e) -> {
                        try {
                            finish(url, r != null ? r : FetchResult.networkError(url, e, System.nanoTime()));
                        } catch (RuntimeException ex) {
                            log.warn("handling {} failed", url.url(), ex);
                        } finally {
                            free.release();
                        }
                    });
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    public synchronized void stop() {
        if (dispatcher == null) return;
        dispatcher.interrupt();
        loaderTimer.shutdownNow();
        dispatcher = null;
    }

    /** Fetches, one at a time, every URL whose host may be asked at the clock's current time. Returns how many. */
    public int runReady() {
        int n = 0;
        while (true) {
            loader.run();
            UrlRecord url = frontier.pollReady();
            if (url == null) return n;
            finish(url, fetcher.fetch(url).join());
            n++;
        }
    }

    private void finish(UrlRecord url, FetchResult r) {
        frontier.done(url, r);
        handler.accept(url, r);
    }

    private void loadQuietly() {
        try {
            loader.run();
        } catch (RuntimeException e) {
            log.warn("loading due URLs failed", e);
        }
    }
}
