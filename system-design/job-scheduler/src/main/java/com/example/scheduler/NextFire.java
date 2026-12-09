package com.example.scheduler;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/**
 * Next occurrence of a five-field cron expression in a time zone, with an explicit daylight-saving rule
 * (article 360, deep dive 7) instead of whatever a library does by default:
 * <ul>
 *   <li>a fixed hour ({@code 30 2 * * *}) fires once per local day: a time in the spring gap moves forward by the
 *       gap's length, a time repeated in autumn fires at its first instance;</li>
 *   <li>a wildcard or step hour ({@code 0 * * * *}) fires at every real instant that matches: nothing in the gap,
 *       both instances in the repeat.</li>
 * </ul>
 * The expression is evaluated on local date-times; this class alone turns them into instants.
 */
@Component
public class NextFire {

    /** First occurrence strictly after the database's now, or null when nothing is left (a one-time schedule). */
    public Instant after(DueSchedule d) {
        return d.cron() == null ? null : next(d.cron(), d.zone(), d.dbNow());
    }

    /** First occurrence strictly after {@code t}. */
    public Instant next(String cron, ZoneId zone, Instant t) {
        CronExpression expr = parse(cron);
        boolean fixedHour = cron.trim().split("\\s+")[1].matches("\\d+");
        // Start a few hours early: in the autumn repeat, a later instant can sit on an earlier local time.
        LocalDateTime local = LocalDateTime.ofInstant(t, zone).minusHours(3);
        Instant best = null;
        while ((local = expr.next(local)) != null) {
            List<Instant> instants = instantsOf(local, zone, fixedHour);
            if (instants.isEmpty()) {
                continue;
            }
            if (best != null && !instants.getFirst().isBefore(best)) {
                return best;                                  // instants only grow from here on
            }
            for (Instant c : instants) {
                if (c.isAfter(t) && (best == null || c.isBefore(best))) {
                    best = c;
                }
            }
        }
        return best;
    }

    /** The real instants a local date-time stands for, under the rule above. */
    static List<Instant> instantsOf(LocalDateTime local, ZoneId zone, boolean fixedHour) {
        List<ZoneOffset> offsets = zone.getRules().getValidOffsets(local);
        if (offsets.size() == 1) {
            return List.of(local.toInstant(offsets.getFirst()));
        }
        if (offsets.isEmpty()) {                              // spring gap: this local time doesn't exist
            return fixedHour ? List.of(ZonedDateTime.ofLocal(local, zone, null).toInstant())  // later by the gap
                             : List.of();
        }
        Instant first = local.toInstant(offsets.get(0));      // autumn repeat: offset before the change comes first
        Instant second = local.toInstant(offsets.get(1));
        return fixedHour ? List.of(first) : List.of(first, second);
    }

    /** Spring's CronExpression has a seconds field; the API takes classic five-field cron. */
    public static CronExpression parse(String cron) {
        if (cron == null || cron.trim().split("\\s+").length != 5) {
            throw new IllegalArgumentException("cron needs five fields: minute hour day-of-month month day-of-week");
        }
        return CronExpression.parse("0 " + cron.trim());
    }
}
