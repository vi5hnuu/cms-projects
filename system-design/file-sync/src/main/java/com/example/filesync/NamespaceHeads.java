package com.example.filesync;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

/**
 * The latest journal position of each namespace, and the waits to wake when one moves. In the design this map
 * lives on every notification server, fed by change data capture of journal inserts; here the commit feeds it.
 */
@Component
public class NamespaceHeads {
    private final Map<Long, Long> heads = new ConcurrentHashMap<>();
    private final Set<Subscription> subscriptions = ConcurrentHashMap.newKeySet();

    /** Namespace ns now has entries up to seq: wake every wait whose cursor for ns is older. */
    public void advance(long ns, long seq) {
        heads.merge(ns, seq, Math::max);
        for (Subscription s : subscriptions) {
            Long cursor = s.wanted.get(ns);
            if (cursor != null && seq > cursor) s.onChange.accept(ns);
        }
    }

    /** Registers interest in future changes past the given cursors (namespace -> cursor). */
    public Subscription subscribe(Map<Long, Long> wanted, Consumer<Long> onChange) {
        Subscription s = new Subscription(wanted, onChange);
        subscriptions.add(s);
        return s;
    }

    /** The namespaces whose known position is already past the given cursor. */
    public List<Long> behind(Map<Long, Long> wanted) {
        return wanted.entrySet().stream()
                .filter(e -> heads.getOrDefault(e.getKey(), 0L) > e.getValue())
                .map(Map.Entry::getKey).sorted().toList();
    }

    int waiting() {
        return subscriptions.size();
    }

    public final class Subscription {
        private final Map<Long, Long> wanted;
        private final Consumer<Long> onChange;

        private Subscription(Map<Long, Long> wanted, Consumer<Long> onChange) {
            this.wanted = Map.copyOf(wanted);
            this.onChange = onChange;
        }

        public void cancel() {
            subscriptions.remove(this);
        }
    }
}
