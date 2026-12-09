package com.example.adclicks;

/** The grouping key of a minute row; the minute itself comes from the window. */
public record MinuteKey(long adId, String country, String device) {
    public static MinuteKey of(Click c) {
        return new MinuteKey(c.adId(), c.country(), c.device());
    }
}
