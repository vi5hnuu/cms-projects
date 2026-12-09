package com.example.adclicks;

import com.example.adclicks.Recount.Row;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Makes a UTC day final (article 330, deep dive 9): cut off at the current end offsets of clicks.raw, wait
 * until the archive has everything below them, recount the day from the archive with the stream's code,
 * compare with the stream's rows, then replace the day's rows and record day_close in one transaction.
 * Clicks of the day at or past the cutoff become adjustments; the day's rows never change again.
 */
@Service
public class DailyClose {
    private static final Duration ARCHIVE_WAIT = Duration.ofSeconds(30);

    public record Result(LocalDate day, long streamClicks, long finalClicks, long streamInvalid, long finalInvalid,
                         int differingRows, Map<Integer, Long> cutoff, Instant closedAt) {
    }

    private record Archived(int partition, long offset, Click click) {
    }

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final KafkaAdmin kafkaAdmin;
    private final Clock clock;

    DailyClose(JdbcClient db, TransactionTemplate tx, KafkaAdmin kafkaAdmin, Clock clock) {
        this.db = db;
        this.tx = tx;
        this.kafkaAdmin = kafkaAdmin;
        this.clock = clock;
    }

    /** Closes the day; closing it again returns the recorded result. */
    public Result close(LocalDate day) {
        Optional<Result> done = find(day);
        if (done.isPresent()) return done.get();

        Map<Integer, Long> cutoff = endOffsets();                       // 1. the input is "below these offsets"
        awaitArchive(cutoff);                                           // 2. the archive must hold all of it
        Map<Row, MinuteCounts> recount = Recount.count(archived(day).stream()   // 3. recount with the stream's code
                .filter(a -> a.offset() < cutoff.getOrDefault(a.partition(), 0L)).map(Archived::click).toList());

        return tx.execute(status -> {
            db.sql("SELECT pg_advisory_xact_lock(?)").param(ClickMinuteSink.CLOSE_LOCK).query().singleRow();
            Optional<Result> raced = find(day);
            if (raced.isPresent()) return raced.get();

            Map<Row, MinuteCounts> stream = streamRows(day);            // 4. compare
            Set<Row> keys = new HashSet<>(stream.keySet());
            keys.addAll(recount.keySet());
            int differing = (int) keys.stream().filter(k -> !recount.getOrDefault(k, MinuteCounts.empty())
                    .equals(stream.getOrDefault(k, MinuteCounts.empty()))).count();

            db.sql("""
                    INSERT INTO day_close (day, stream_clicks, final_clicks, stream_invalid, final_invalid,
                                           differing_rows, closed_at) VALUES (?, ?, ?, ?, ?, ?, ?)""")
                    .params(day, total(stream, MinuteCounts::clicks), total(recount, MinuteCounts::clicks),
                            total(stream, MinuteCounts::invalidClicks), total(recount, MinuteCounts::invalidClicks),
                            differing, Timestamp.from(clock.instant()))
                    .update();
            cutoff.forEach((partition, offset) ->
                    db.sql("INSERT INTO close_cutoff (day, kpartition, end_offset) VALUES (?, ?, ?)")
                            .params(day, partition, offset).update());

            deleteDay(day);                                             // 5. publish: replace the day's rows
            recount.forEach((r, c) -> db.sql("""
                    INSERT INTO click_minute (ad_id, minute, country, device, clicks, invalid_clicks, spend_micros, version)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 0)""")
                    .params(r.adId(), Timestamp.from(r.minute()), r.country(), r.device(),
                            c.clicks(), c.invalidClicks(), c.spendMicros())
                    .update());
            return find(day).orElseThrow();
        });
    }

    /**
     * Turns the closed day's clicks at or past the cutoff into late_click adjustments. A late click is
     * charged only if its impression had no billable click (decisions of the closed day are never revisited).
     * The adjustment ID comes from the click ID, so running this again inserts nothing twice.
     */
    public int adjust(LocalDate day) {
        Map<Integer, Long> cutoff = db.sql("SELECT kpartition, end_offset FROM close_cutoff WHERE day = ?")
                .param(day).query((rs, n) -> Map.entry(rs.getInt(1), rs.getLong(2))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        if (find(day).isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT, day + " is not closed");
        awaitArchive(endOffsets());

        Map<String, Seen> impressions = new HashMap<>();
        List<Archived> all = archived(day);
        all.stream().filter(a -> a.offset() < cutoff.getOrDefault(a.partition(), 0L)).map(Archived::click)
                .sorted(Comparator.comparing(Click::orderKey))
                .forEach(c -> impressions.put(c.impressionId(),
                        Classifier.classify(impressions.getOrDefault(c.impressionId(), Seen.NONE), c, out -> { })));

        int inserted = 0;
        List<Click> late = all.stream().filter(a -> a.offset() >= cutoff.getOrDefault(a.partition(), 0L))
                .map(Archived::click).sorted(Comparator.comparing(Click::orderKey)).toList();
        for (Click c : late) {
            Seen seen = impressions.getOrDefault(c.impressionId(), Seen.NONE);
            Decision d = Classifier.decide(seen, c);
            if (d == Decision.BILL) {
                inserted += db.sql("""
                        INSERT INTO adjustments (adjustment_id, day, ad_id, kind, clicks, spend_micros, click_id)
                        VALUES (?, ?, ?, 'late_click', 1, ?, ?) ON CONFLICT (adjustment_id) DO NOTHING""")
                        .params("late:" + c.clickId(), day, c.adId(), c.priceMicros(), c.clickId()).update();
            }
            if (d != Decision.DROP) impressions.put(c.impressionId(), seen.with(c, d == Decision.BILL ? c : seen.billed()));
        }
        return inserted;
    }

    public Optional<Result> find(LocalDate day) {
        Map<Integer, Long> cutoff = new TreeMap<>();
        db.sql("SELECT kpartition, end_offset FROM close_cutoff WHERE day = ?").param(day)
                .query((rs, n) -> cutoff.put(rs.getInt(1), rs.getLong(2))).list();
        return db.sql("""
                SELECT stream_clicks, final_clicks, stream_invalid, final_invalid, differing_rows, closed_at
                FROM day_close WHERE day = ?""").param(day)
                .query((rs, n) -> new Result(day, rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                        rs.getInt(5), cutoff, rs.getTimestamp(6).toInstant()))
                .optional();
    }

    private Map<Row, MinuteCounts> streamRows(LocalDate day) {
        Map<Row, MinuteCounts> rows = new TreeMap<>();
        db.sql("""
                SELECT ad_id, minute, country, device, clicks, invalid_clicks, spend_micros FROM click_minute
                WHERE minute >= ? AND minute < ?""")
                .params(start(day), start(day.plusDays(1)))
                .query((rs, n) -> rows.put(
                        new Row(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getString(3), rs.getString(4)),
                        new MinuteCounts(rs.getLong(5), rs.getLong(6), rs.getLong(7))))
                .list();
        return rows;
    }

    private void deleteDay(LocalDate day) {
        db.sql("DELETE FROM click_minute WHERE minute >= ? AND minute < ?")
                .params(start(day), start(day.plusDays(1))).update();
    }

    private List<Archived> archived(LocalDate day) {
        return db.sql("""
                SELECT kpartition, koffset, click_id, impression_id, ad_id, country, device, price_micros,
                       event_time, invalid_reason
                FROM clicks_raw WHERE event_time >= ? AND event_time < ?""")
                .params(start(day), start(day.plusDays(1)))
                .query((rs, n) -> new Archived(rs.getInt(1), rs.getLong(2), new Click(rs.getString(3),
                        rs.getString(4), rs.getLong(5), rs.getString(6), rs.getString(7), rs.getLong(8),
                        rs.getTimestamp(9).toInstant(), rs.getString(10), null)))
                .list();
    }

    private Map<Integer, Long> endOffsets() {
        try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
            Set<TopicPartition> partitions = admin.describeTopics(Set.of("clicks.raw")).allTopicNames().get()
                    .get("clicks.raw").partitions().stream()
                    .map(p -> new TopicPartition("clicks.raw", p.partition())).collect(Collectors.toSet());
            Map<TopicPartition, ListOffsetsResultInfo> ends = admin.listOffsets(
                    partitions.stream().collect(Collectors.toMap(p -> p, p -> OffsetSpec.latest()))).all().get();
            Map<Integer, Long> cutoff = new TreeMap<>();
            ends.forEach((p, info) -> cutoff.put(p.partition(), info.offset()));
            return cutoff;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    /** Waits until the archiver's committed offsets reach the given offsets in every partition. */
    private void awaitArchive(Map<Integer, Long> offsets) {
        Instant deadline = Instant.now().plus(ARCHIVE_WAIT);
        try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
            while (true) {
                Map<TopicPartition, OffsetAndMetadata> committed =
                        admin.listConsumerGroupOffsets(Archiver.GROUP).partitionsToOffsetAndMetadata().get();
                boolean complete = offsets.entrySet().stream().allMatch(e -> {
                    OffsetAndMetadata m = committed.get(new TopicPartition("clicks.raw", e.getKey()));
                    return e.getValue() == 0 || (m != null && m.offset() >= e.getValue());
                });
                if (complete) return;
                if (Instant.now().isAfter(deadline))
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "the archive is behind the cutoff");
                Thread.sleep(200);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    private static Timestamp start(LocalDate day) {
        return Timestamp.from(day.atStartOfDay(ZoneOffset.UTC).toInstant());
    }

    private static long total(Map<Row, MinuteCounts> rows, java.util.function.ToLongFunction<MinuteCounts> f) {
        return rows.values().stream().mapToLong(f).sum();
    }
}
