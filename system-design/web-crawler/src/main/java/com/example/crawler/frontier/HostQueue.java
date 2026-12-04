package com.example.crawler.frontier;

import com.example.crawler.host.HostState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.concurrent.Delayed;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A back queue of article 291: the due URLs of exactly one host, best first, plus that host's clock. As a
 * {@link Delayed} it sits in the frontier's DelayQueue (a min-heap of host clocks) until the clock allows
 * the next request. The clock lives in the host's state, so it survives an empty queue and a restart.
 */
public final class HostQueue implements Delayed {
    private static final AtomicLong ORDER = new AtomicLong();
    private static final Comparator<Entry> BEST_FIRST =
        Comparator.comparingDouble((Entry e) -> -e.url().priority()).thenComparingLong(Entry::seq);

    private record Entry(UrlRecord url, long seq) {}

    private final HostState state;
    private final Clock clock;
    private final long order = ORDER.incrementAndGet();      // ties between equal clocks: first host seen first
    private final PriorityQueue<Entry> urls = new PriorityQueue<>(BEST_FIRST);
    private long seq;
    boolean idle = true;                                     // neither in the heap nor in flight (guarded by the frontier)

    HostQueue(HostState state, Clock clock) {
        this.state = state;
        this.clock = clock;
    }

    public String host() {
        return state.host();
    }

    public HostState state() {
        return state;
    }

    public synchronized void offer(UrlRecord url) {
        urls.add(new Entry(url, seq++));
    }

    public synchronized UrlRecord poll() {
        Entry e = urls.poll();
        return e == null ? null : e.url();
    }

    public synchronized boolean isEmpty() {
        return urls.isEmpty();
    }

    public synchronized int size() {
        return urls.size();
    }

    /** Raises a queued URL's priority (the refetch API); false if it isn't here. */
    public synchronized boolean raise(long fp, double priority) {
        Entry found = urls.stream().filter(e -> e.url().fp() == fp).findFirst().orElse(null);
        if (found == null) return false;
        urls.remove(found);
        urls.add(new Entry(found.url().withPriority(Math.max(priority, found.url().priority())), found.seq()));
        return true;
    }

    public Duration delay() {
        return state.delay();
    }

    public void delay(Duration d) {
        state.delay(d);
    }

    public Instant wakeAt() {
        return state.nextFetchAt();
    }

    /** Sets the host's clock: no request before {@code t}. Only while the queue is out of the heap. */
    public HostQueue wakeAt(Instant t) {
        state.nextFetchAt(t);
        return this;
    }

    @Override
    public long getDelay(TimeUnit unit) {
        return unit.convert(Duration.between(clock.instant(), state.nextFetchAt()));
    }

    @Override
    public int compareTo(Delayed other) {
        HostQueue o = (HostQueue) other;
        int c = wakeAt().compareTo(o.wakeAt());
        return c != 0 ? c : Long.compare(order, o.order);
    }
}
