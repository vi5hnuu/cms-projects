package com.example.crawler.crawl;

import com.example.crawler.frontier.Frontier;
import java.time.Clock;

/**
 * Moves due URLs from PostgreSQL (the frontier's disk) into the in-memory frontier, best first, while the
 * frontier has room: the "memory buffer in front of disk" of article 291.
 */
public class FrontierLoader {
    private final UrlRepository urls;
    private final Frontier frontier;
    private final Clock clock;
    private final int capacity;

    public FrontierLoader(UrlRepository urls, Frontier frontier, Clock clock, int capacity) {
        this.urls = urls;
        this.frontier = frontier;
        this.clock = clock;
        this.capacity = capacity;
    }

    /** Returns how many URLs were moved into memory. */
    public synchronized int load() {
        int room = capacity - frontier.size();
        if (room <= 0) return 0;
        var due = urls.takeDue(clock.instant(), room);
        due.forEach(frontier::add);
        return due.size();
    }
}
