package com.example.shortener.clicks;

import com.example.shortener.clicks.StatsRepository.MinuteCount;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Consumes the clicks topic and counts clicks per link, minute (of the click, not of arrival),
 * country and bot flag. Each partition's batch is applied with its last offset in one statement,
 * so a crash between writing counts and committing Kafka offsets can't double them.
 * Simplification: counts are added as events arrive instead of holding each minute open until
 * the watermark; the watermark is only reported as complete_until.
 */
@Component
public class ClickAggregator {
    private final StatsRepository stats;
    private final JsonMapper json;

    public ClickAggregator(StatsRepository stats, JsonMapper json) {
        this.stats = stats;
        this.json = json;
    }

    @KafkaListener(topics = ClickBuffer.TOPIC, groupId = "click-aggregator")
    public void consume(List<ConsumerRecord<String, String>> records) {
        Map<Integer, List<ConsumerRecord<String, String>>> byPartition = new TreeMap<>();
        for (ConsumerRecord<String, String> r : records) {
            byPartition.computeIfAbsent(r.partition(), p -> new ArrayList<>()).add(r);
        }
        byPartition.forEach(this::apply);
    }

    /** Applies one partition's records, skipping any the counts already include. */
    public void apply(int partition, List<ConsumerRecord<String, String>> records) {
        long applied = stats.appliedOffset(partition);   // a replay may start before it and end after it
        Map<MinuteKey, Long> counts = new LinkedHashMap<>();
        long lastOffset = -1;
        Instant maxEventTime = Instant.EPOCH;
        for (ConsumerRecord<String, String> r : records) {
            if (r.offset() <= applied) continue;
            ClickEvent e = json.readValue(r.value(), ClickEvent.class);
            counts.merge(new MinuteKey(e.code(), e.at().truncatedTo(ChronoUnit.MINUTES), e.country(), e.bot()), 1L, Long::sum);
            lastOffset = Math.max(lastOffset, r.offset());
            if (e.at().isAfter(maxEventTime)) maxEventTime = e.at();
        }
        if (lastOffset < 0) return;
        List<MinuteCount> rows = counts.entrySet().stream()
                .map(c -> new MinuteCount(c.getKey().code(), c.getKey().minute(), c.getKey().country(), c.getKey().bot(), c.getValue()))
                .toList();
        stats.flush(partition, lastOffset, maxEventTime, rows);
    }

    private record MinuteKey(String code, Instant minute, String country, boolean bot) {}
}
