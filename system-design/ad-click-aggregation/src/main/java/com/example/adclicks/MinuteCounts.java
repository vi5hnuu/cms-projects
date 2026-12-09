package com.example.adclicks;

/** A full minute row's values (not an increment), so writing it twice is harmless. */
public record MinuteCounts(long clicks, long invalidClicks, long spendMicros) {
    public static MinuteCounts empty() {
        return new MinuteCounts(0, 0, 0);
    }

    public MinuteCounts add(Click c) {
        return switch (c.outcome()) {
            case BILLED -> new MinuteCounts(clicks + 1, invalidClicks, spendMicros + c.priceMicros());
            case INVALID -> new MinuteCounts(clicks, invalidClicks + 1, spendMicros);
            case MOVED_TO_INVALID -> new MinuteCounts(clicks - 1, invalidClicks + 1, spendMicros - c.priceMicros());
        };
    }
}
