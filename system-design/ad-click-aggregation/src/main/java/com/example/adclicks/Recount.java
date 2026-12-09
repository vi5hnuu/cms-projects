package com.example.adclicks;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The daily close's recount: the archived clicks of a day, classified with the stream's own code
 * ({@link Classifier#classify}) in (event time, click ID) order, so arrival order can't change the answer.
 */
public final class Recount {
    /** One minute row: the stream's window key plus its minute. */
    public record Row(long adId, Instant minute, String country, String device) implements Comparable<Row> {
        private static final Comparator<Row> ORDER = Comparator.comparingLong(Row::adId)
                .thenComparing(Row::minute).thenComparing(Row::country).thenComparing(Row::device);

        @Override
        public int compareTo(Row other) {
            return ORDER.compare(this, other);
        }
    }

    private Recount() {
    }

    public static Map<Row, MinuteCounts> count(List<Click> clicks) {
        Map<String, Seen> impressions = new HashMap<>();
        Map<Row, MinuteCounts> rows = new TreeMap<>();
        clicks.stream().sorted(Comparator.comparing(Click::orderKey)).forEach(click -> {
            Seen seen = impressions.getOrDefault(click.impressionId(), Seen.NONE);
            impressions.put(click.impressionId(), Classifier.classify(seen, click, c ->
                    rows.merge(new Row(c.adId(), c.minute(), c.country(), c.device()),
                            MinuteCounts.empty().add(c), Recount::sum)));
        });
        return rows;
    }

    private static MinuteCounts sum(MinuteCounts a, MinuteCounts b) {
        return new MinuteCounts(a.clicks() + b.clicks(), a.invalidClicks() + b.invalidClicks(),
                a.spendMicros() + b.spendMicros());
    }
}
