package com.example.feed;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * A stand-in for the ranking service: a score from how the post arrived (friend, own, page) and its age,
 * then the diversity rule "never the same author twice in a row" (article 296). Deterministic for a
 * given clock, which is all the paging and snapshot logic needs; the staged model is article 296's runnable.
 */
@Component
class Ranker {
    static final Duration HALF_LIFE = Duration.ofHours(12);

    List<FeedEntry> rank(List<FeedEntry> cands, Map<Long, Instant> createdAt, Instant now) {
        Comparator<FeedEntry> byScore = Comparator
                .comparingDouble((FeedEntry e) -> score(e, createdAt.getOrDefault(e.postId(), now), now)).reversed()
                .thenComparing(Comparator.comparingLong(FeedEntry::postId).reversed());
        return diversify(cands.stream().sorted(byScore).toList());
    }

    static double score(FeedEntry e, Instant created, Instant now) {
        double weight = switch (e.via()) {
            case FRIEND -> 1.0;
            case SELF -> 0.8;
            case PAGE -> 0.6;
        };
        double hours = Math.max(0, Duration.between(created, now).toMillis()) / 3_600_000.0;
        return weight * Math.pow(0.5, hours / (HALF_LIFE.toMinutes() / 60.0));
    }

    /** Greedy: take the best entry whose author differs from the previous one; if none, the best one. */
    static List<FeedEntry> diversify(List<FeedEntry> ranked) {
        List<FeedEntry> out = new ArrayList<>(ranked.size());
        LinkedList<FeedEntry> rest = new LinkedList<>(ranked);
        while (!rest.isEmpty()) {
            String last = out.isEmpty() ? null : out.getLast().authorId();
            FeedEntry pick = rest.stream().filter(e -> !e.authorId().equals(last)).findFirst().orElse(rest.getFirst());
            rest.remove(pick);
            out.add(pick);
        }
        return out;
    }
}
