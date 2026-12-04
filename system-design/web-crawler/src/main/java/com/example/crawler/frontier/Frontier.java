package com.example.crawler.frontier;

import com.example.crawler.fetch.FetchResult;
import com.example.crawler.host.Hosts;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.DelayQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The in-memory URL frontier of article 291: one queue per host (best URL first) and a heap of host clocks.
 * A fetch slot gets the host whose clock allows a request soonest; while that host's request is in flight its
 * queue is out of the heap, so a host never has two requests at once. When the fetch ends, the host's delay
 * adapts and its queue goes back into the heap at "now + delay".
 * The frontier holds only URLs that are due; the rest wait in PostgreSQL (the loader moves them in).
 */
public class Frontier {
    private final Clock clock;
    private final Hosts hosts;
    private final Politeness politeness;
    private final DelayQueue<HostQueue> ready = new DelayQueue<>();
    private final Map<String, HostQueue> queues = new ConcurrentHashMap<>();
    private final Map<String, HostQueue> inFlight = new ConcurrentHashMap<>();
    private final AtomicInteger size = new AtomicInteger();

    public Frontier(Clock clock, Hosts hosts, Politeness politeness) {
        this.clock = clock;
        this.hosts = hosts;
        this.politeness = politeness;
    }

    public synchronized void add(UrlRecord url) {
        HostQueue q = queues.computeIfAbsent(url.host(), h -> new HostQueue(hosts.get(h), clock));
        q.offer(url);
        size.incrementAndGet();
        if (q.idle) {                       // back into the heap at the host's existing clock: an empty queue
            q.idle = false;                 // doesn't reset politeness
            ready.put(q);
        }
    }

    // Next URL for a free fetch slot: the host whose clock allows a request soonest.
    public UrlRecord next() throws InterruptedException {
        HostQueue q = ready.take();                    // DelayQueue<HostQueue>: blocks until a clock expires
        UrlRecord url = q.poll();
        inFlight.put(q.host(), q);                     // not back in the heap until the fetch ends
        size.decrementAndGet();
        return url;
    }

    /** Like {@link #next()} but never blocks: null if no host may be asked at the clock's current time. */
    public UrlRecord pollReady() {
        HostQueue q = ready.poll();
        if (q == null) return null;
        UrlRecord url = q.poll();
        inFlight.put(q.host(), q);
        size.decrementAndGet();
        return url;
    }

    public synchronized void done(UrlRecord url, FetchResult r) {
        HostQueue q = inFlight.remove(url.host());
        Politeness.Next next = politeness.next(q.delay(), q.state(), r);   // faster when healthy, back off on trouble
        q.delay(next.delay());
        if (r.requeue()) {                                  // robots.txt was fetched first, or a retry after trouble
            q.offer(r.outcome() == FetchResult.Outcome.ROBOTS ? url : url.nextAttempt());
            size.incrementAndGet();
        }
        q.wakeAt(clock.instant().plus(next.untilNext()));   // the delay, or longer after Retry-After or an error streak
        if (!q.isEmpty()) ready.put(q);
        else q.idle = true;                                 // an empty queue keeps its clock for the next URL
    }

    /** Raises the priority of a URL waiting in memory (the refetch API); false if it isn't here. */
    public synchronized boolean raise(String host, long fp, double priority) {
        HostQueue q = queues.get(host);
        return q != null && q.raise(fp, priority);     // the heap orders hosts by clock, so it needs no change
    }

    /** When the earliest host clock in the heap expires (tests jump the clock there). */
    public synchronized Optional<Instant> nextWakeAt() {
        HostQueue q = ready.peek();
        return q == null ? Optional.empty() : Optional.of(q.wakeAt());
    }

    public int size() {
        return size.get();
    }

    public int queued(String host) {
        HostQueue q = queues.get(host);
        return q == null ? 0 : q.size();
    }

    public boolean inFlight(String host) {
        return inFlight.containsKey(host);
    }

    public synchronized void clear() {
        ready.clear();
        queues.clear();
        inFlight.clear();
        size.set(0);
    }
}
