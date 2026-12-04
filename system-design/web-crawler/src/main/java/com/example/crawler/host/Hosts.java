package com.example.crawler.host;

import com.example.crawler.CrawlerProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Every host this node has seen, in memory (the durable copy is the hosts table, loaded at startup). */
public class Hosts {
    private final Map<String, HostState> hosts = new ConcurrentHashMap<>();
    private final Duration initialDelay;
    private final Clock clock;

    public Hosts(Duration initialDelay, Clock clock) {
        this.initialDelay = initialDelay;
        this.clock = clock;
    }

    public Hosts(CrawlerProperties props, Clock clock) {
        this(props.politeness().initialDelay(), clock);
    }

    /** The host's state, created with the default delay and a clock that allows a request now. */
    public HostState get(String host) {
        return hosts.computeIfAbsent(host, h -> new HostState(h, initialDelay, Instant.now(clock)));
    }

    public HostState find(String host) {
        return hosts.get(host);
    }

    public void put(HostState state) {
        hosts.put(state.host(), state);
    }

    public Collection<HostState> all() {
        return hosts.values();
    }

    public void clear() {
        hosts.clear();
    }
}
