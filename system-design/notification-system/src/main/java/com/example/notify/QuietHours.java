package com.example.notify;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;

/**
 * When may a deferred delivery go out? Quiet hours are local wall-clock times plus a time zone,
 * converted to UTC for each night separately, never once (article 294, deep dive 8).
 */
public final class QuietHours {
    private QuietHours() {}

    /** {@code t} itself if it is outside the window, otherwise the local end of the window as an instant. */
    public static Instant releaseAt(Instant t, ZoneId zone, LocalTime start, LocalTime end) {
        LocalDateTime local = LocalDateTime.ofInstant(t, zone);
        LocalTime now = local.toLocalTime();
        boolean crossesMidnight = start.isAfter(end);
        boolean quiet = crossesMidnight
                ? !now.isBefore(start) || now.isBefore(end)          // 21:00-07:00
                : !now.isBefore(start) && now.isBefore(end);         // 08:00-16:00 (a night-shift worker)
        if (!quiet) return t;
        LocalDateTime release = local.toLocalDate().plusDays(crossesMidnight && !now.isBefore(start) ? 1 : 0).atTime(end);
        // An end time inside the spring-forward gap (02:30 on the night 02:00-03:00 doesn't exist) is shifted
        // later by the gap, to 03:30: for quiet hours, later is the safe direction.
        return release.atZone(zone).toInstant();
    }
}
