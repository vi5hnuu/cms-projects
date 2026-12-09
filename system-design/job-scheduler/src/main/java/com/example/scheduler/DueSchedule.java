package com.example.scheduler;

import java.time.Instant;
import java.time.ZoneId;

/** A schedule the fire step locked because its next occurrence is due. {@code dbNow} is the database's clock. */
public record DueSchedule(long id, String cron, ZoneId zone, Instant nextFireAt, MissedPolicy.Missed missed, Instant dbNow) {
}
