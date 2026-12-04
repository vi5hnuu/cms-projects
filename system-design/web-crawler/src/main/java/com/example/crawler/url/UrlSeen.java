package com.example.crawler.url;

import java.util.Collection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Article 290's decision for the URL-seen test: an exact in-memory set of 64-bit fingerprints (no false
 * "seen" answers, unlike a Bloom filter alone). "Seen" means known, not fetched: when to fetch is the
 * frontier's business. PostgreSQL's primary key on url_fp is the durable copy; the set is rebuilt from it
 * at startup.
 */
public class UrlSeen {
    private final Set<Long> fingerprints = ConcurrentHashMap.newKeySet();

    /** True if the fingerprint was new (and is now known). */
    public boolean add(long fp) {
        return fingerprints.add(fp);
    }

    public boolean contains(long fp) {
        return fingerprints.contains(fp);
    }

    public void addAll(Collection<Long> fps) {
        fingerprints.addAll(fps);
    }

    public int size() {
        return fingerprints.size();
    }

    public void clear() {
        fingerprints.clear();
    }
}
