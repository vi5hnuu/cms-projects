package com.example.scheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Which due occurrences become runs (article 360, deep dive 7). An occurrence is missed when it is found more than
 * 60 s after its time (the project has no flexible windows): after an outage, or a long backlog.
 */
@Component
public class MissedPolicy {
    public enum Missed { LATEST, ALL, NONE }

    static final Duration GRACE = Duration.ofSeconds(60);
    static final int MAX_CATCH_UP = 1000;           // "all" runs at most this many occurrences per outage

    private final NextFire nextFire;

    public MissedPolicy(NextFire nextFire) {
        this.nextFire = nextFire;
    }

    public List<Occurrence> occurrencesToRun(DueSchedule d) {
        List<Instant> due = new ArrayList<>();
        Instant latest = null;
        for (Instant t = d.nextFireAt(); t != null && !t.isAfter(d.dbNow()); t = next(d, t)) {
            if (due.size() < MAX_CATCH_UP) {
                due.add(t);
            }
            latest = t;
        }
        List<Instant> chosen = switch (d.missed()) {
            case ALL -> due;                                            // every occurrence, oldest first
            case LATEST -> latest == null ? List.of() : List.of(latest); // only the most recent, however late
            case NONE -> due.stream().filter(t -> !missed(t, d.dbNow())).toList();  // only the ones on time
        };
        return chosen.stream().map(t -> Occurrence.of(d.id(), t)).toList();
    }

    static boolean missed(Instant occurrence, Instant now) {
        return Duration.between(occurrence, now).compareTo(GRACE) > 0;
    }

    private Instant next(DueSchedule d, Instant t) {
        return d.cron() == null ? null : nextFire.next(d.cron(), d.zone(), t);
    }
}
