package com.example.adclicks;

import java.time.Duration;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Grouped;
import org.apache.kafka.streams.kstream.Materialized;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.kstream.TimeWindows;
import org.apache.kafka.streams.kstream.Windowed;
import org.apache.kafka.streams.kstream.WindowedSerdes;
import org.apache.kafka.streams.state.Stores;

/**
 * The aggregator: classify per impression, then count per (ad, country, device) in 1-minute event-time
 * windows that accept late clicks for 2 more minutes. Event time comes from each click ({@link ClickTimestamps}).
 * Runs with processing.guarantee=exactly_once_v2 (application.yml).
 */
public class ClickTopology {
    private final Serde<Click> clickSerde;
    private final Serde<MinuteCounts> countsSerde;
    private final Serde<MinuteKey> minuteKeySerde = Json.serde(MinuteKey.class);
    private final Serde<Windowed<MinuteKey>> windowedKeySerde = windowedKeySerde();

    public ClickTopology() {
        this(Json.serde(Click.class), Json.serde(MinuteCounts.class));
    }

    /** Tests pass their own serdes (the exactly-once test makes one fail once, to crash the stream thread). */
    public ClickTopology(Serde<Click> clickSerde, Serde<MinuteCounts> countsSerde) {
        this.clickSerde = clickSerde;
        this.countsSerde = countsSerde;
    }

    public static Serde<Windowed<MinuteKey>> windowedKeySerde() {
        return new WindowedSerdes.TimeWindowedSerde<>(Json.serde(MinuteKey.class), Duration.ofMinutes(1).toMillis());
    }

    public void build(StreamsBuilder builder) {
        builder.addStateStore(Stores.keyValueStoreBuilder(
                Stores.persistentKeyValueStore(Classifier.STORE), Serdes.String(), Json.serde(Seen.class)));

        builder.stream("clicks.raw", Consumed.with(Serdes.String(), clickSerde))     // key: impression ID
            .processValues(Classifier::new, "billed-impressions")                     // one billable click per impression
            .selectKey((impressionId, c) -> MinuteKey.of(c))                          // ad, country, device
            .groupByKey(Grouped.with(minuteKeySerde, clickSerde))
            .windowedBy(TimeWindows.ofSizeAndGrace(Duration.ofMinutes(1), Duration.ofMinutes(2)))
            .aggregate(MinuteCounts::empty, (k, click, counts) -> counts.add(click),
                       Materialized.with(minuteKeySerde, countsSerde))
            .toStream()
            .to("click_minute.updates", Produced.with(windowedKeySerde, countsSerde));
    }
}
