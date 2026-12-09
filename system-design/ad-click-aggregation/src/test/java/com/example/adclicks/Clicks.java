package com.example.adclicks;

import java.time.Instant;

/** Test clicks on 26 November 2026 (UTC), as in articles 328-330. */
final class Clicks {
    static final String DAY = "2026-11-26";

    private Clicks() {
    }

    static Instant at(String hhmmss) {
        return Instant.parse(DAY + "T" + hhmmss + "Z");
    }

    /** A valid click of ad 5520931 (Nepal, phone, 0.18 USD) or ad 6100417 (Germany, desktop, 0.24 EUR). */
    static Click click(String clickId, String impressionId, long adId, String hhmmss) {
        boolean first = adId == 5520931;
        return new Click(clickId, impressionId, adId, first ? "NP" : "DE", first ? "phone" : "desktop",
                first ? 180_000 : 240_000, at(hhmmss), null, null);
    }

    static Click invalid(String clickId, String impressionId, long adId, String hhmmss, String reason) {
        Click c = click(clickId, impressionId, adId, hhmmss);
        return new Click(c.clickId(), c.impressionId(), c.adId(), c.country(), c.device(), c.priceMicros(),
                c.eventTime(), reason, null);
    }
}
