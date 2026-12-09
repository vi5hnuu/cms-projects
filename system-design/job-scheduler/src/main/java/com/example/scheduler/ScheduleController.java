package com.example.scheduler;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Create a schedule (cron in a time zone, or one time), and list its runs. */
@RestController
public class ScheduleController {
    public record ScheduleSpec(String cron, String timeZone, Instant at) {}
    public record Target(String url, String queue) {}
    public record CreateSchedule(ScheduleSpec schedule, Target target, JsonNode payload, String missed) {}
    public record Created(long id, List<Instant> nextOccurrences) {}

    private final Schedules schedules;
    private final Runs runs;
    private final NextFire nextFire;
    private final Clock clock;

    public ScheduleController(Schedules schedules, Runs runs, NextFire nextFire, Clock clock) {
        this.schedules = schedules;
        this.runs = runs;
        this.nextFire = nextFire;
        this.clock = clock;
    }

    @PostMapping("/v1/schedules")
    public ResponseEntity<Created> create(@RequestBody CreateSchedule req) {
        ScheduleSpec s = require(req.schedule(), "schedule");
        Target t = require(req.target(), "target");
        if ((s.cron() == null) == (s.at() == null)) {
            throw new IllegalArgumentException("schedule needs exactly one of cron or at");
        }
        if ((t.url() == null) == (t.queue() == null)) {
            throw new IllegalArgumentException("target needs exactly one of url or queue");
        }
        if (t.url() != null && !t.url().matches("https?://.+")) {
            throw new IllegalArgumentException("target.url must be http(s)");
        }
        ZoneId zone = ZoneId.of(s.timeZone() == null ? "UTC" : s.timeZone());
        var missed = MissedPolicy.Missed.valueOf((req.missed() == null ? "latest" : req.missed()).toUpperCase(Locale.ROOT));

        // The answer shows the next three occurrences, so the customer sees how cron and time zone were read.
        List<Instant> next = new ArrayList<>();
        if (s.cron() != null) {
            NextFire.parse(s.cron());
            for (Instant i = clock.instant(); next.size() < 3; ) {
                next.add(i = nextFire.next(s.cron(), zone, i));
            }
        } else {
            next.add(s.at().truncatedTo(ChronoUnit.SECONDS));
        }
        String payload = req.payload() == null ? "{}" : req.payload().toString();
        long id = schedules.create(s.cron(), zone, t.url(), t.queue(), payload, missed, next.getFirst());
        return ResponseEntity.created(URI.create("/v1/schedules/" + id)).body(new Created(id, next));
    }

    @GetMapping("/v1/schedules/{id}/runs")
    public List<Runs.RunView> runs(@PathVariable long id) {
        return runs.forSchedule(id);
    }

    @ExceptionHandler({IllegalArgumentException.class, java.time.DateTimeException.class})
    ResponseEntity<Map<String, String>> badRequest(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", String.valueOf(e.getMessage())));
    }

    private static <T> T require(T value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }
}
