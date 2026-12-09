package com.example.adclicks;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;

/**
 * One click as the click server wrote it to {@code clicks.raw}. The classifier fills in {@code outcome};
 * {@code invalidReason} is set by the click server (bad token, expired, GIVT) or by the classifier ("duplicate").
 */
public record Click(String clickId, String impressionId, long adId, String country, String device,
                    long priceMicros, Instant eventTime, String invalidReason, Outcome outcome) {

    /** What a classified click does to its minute's counts. */
    public enum Outcome {
        BILLED,           // +1 click, +price
        INVALID,          // +1 invalid click
        MOVED_TO_INVALID  // a swap: this click was billed earlier, now it is a duplicate (-1 click, +1 invalid, -price)
    }

    /** The billable click of an impression is the one with the smallest (event time, click ID). */
    public record OrderKey(Instant eventTime, String clickId) implements Comparable<OrderKey> {
        private static final Comparator<OrderKey> ORDER =
                Comparator.comparing(OrderKey::eventTime).thenComparing(OrderKey::clickId);

        @Override
        public int compareTo(OrderKey other) {
            return ORDER.compare(this, other);
        }
    }

    public boolean valid() {
        return invalidReason == null;
    }

    public OrderKey orderKey() {
        return new OrderKey(eventTime, clickId);
    }

    public Instant minute() {
        return eventTime.truncatedTo(ChronoUnit.MINUTES);
    }

    public Click as(Outcome newOutcome, String reason) {
        return new Click(clickId, impressionId, adId, country, device, priceMicros, eventTime, reason, newOutcome);
    }
}
