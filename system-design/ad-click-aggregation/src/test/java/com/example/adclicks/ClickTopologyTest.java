package com.example.adclicks;

import static com.example.adclicks.Clicks.at;
import static com.example.adclicks.Clicks.click;
import static com.example.adclicks.Clicks.invalid;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.kstream.Windowed;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The aggregator's event-time behaviour, driven record by record without a broker. */
class ClickTopologyTest {
    private TopologyTestDriver driver;
    private TestInputTopic<String, Click> clicks;
    private TestOutputTopic<Windowed<MinuteKey>, MinuteCounts> updates;
    private final Map<String, MinuteCounts> rows = new HashMap<>();   // "adId HH:mm" -> latest counts

    @BeforeEach
    void start() throws Exception {
        StreamsBuilder builder = new StreamsBuilder();
        new ClickTopology().build(builder);
        Properties props = new Properties();
        props.put(StreamsConfig.APPLICATION_ID_CONFIG, "topology-test");
        props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "unused:9092");
        props.put(StreamsConfig.STATESTORE_CACHE_MAX_BYTES_CONFIG, 0);          // emit every update
        props.put(StreamsConfig.DEFAULT_TIMESTAMP_EXTRACTOR_CLASS_CONFIG, ClickTimestamps.class);
        props.put(StreamsConfig.STATE_DIR_CONFIG, Files.createTempDirectory("streams").toString());
        driver = new TopologyTestDriver(builder.build(), props);
        clicks = driver.createInputTopic("clicks.raw", new StringSerializer(), Json.serde(Click.class).serializer());
        updates = driver.createOutputTopic("click_minute.updates",
                ClickTopology.windowedKeySerde().deserializer(), Json.serde(MinuteCounts.class).deserializer());
    }

    @AfterEach
    void stop() {
        driver.close();
    }

    /** The click server's write: key = impression ID, record timestamp = event time. */
    private void send(Click c) {
        clicks.pipeInput(c.impressionId(), c, c.eventTime());
    }

    private MinuteCounts row(long adId, String hhmm) {
        updates.readKeyValuesToList().forEach(kv -> rows.put(
                kv.key.key().adId() + " " + kv.key.window().startTime(), kv.value));
        return rows.get(adId + " " + at(hhmm + ":00"));
    }

    @Test
    void resentCopyVanishesSecondClickIsInvalid() {
        send(click("c03", "i3", 5520931, "18:12:58"));
        send(click("c03", "i3", 5520931, "18:12:58"));                       // resent copy, same click ID
        send(click("c04", "i3", 5520931, "18:12:59"));                       // double tap: new click ID
        send(invalid("c10", "i9", 5520931, "18:12:30", "bad_token"));        // the click server's verdict

        assertThat(row(5520931, "18:12")).isEqualTo(new MinuteCounts(1, 2, 180_000));
    }

    @Test
    void earlierClickArrivingLaterIsBilledInItsOwnMinute() {
        send(click("c20", "i1", 5520931, "18:13:30"));                       // billed first
        send(click("c19", "i1", 5520931, "18:12:50"));                       // earlier click, arrives later

        assertThat(row(5520931, "18:12")).isEqualTo(new MinuteCounts(1, 0, 180_000));
        assertThat(row(5520931, "18:13")).isEqualTo(new MinuteCounts(0, 1, 0));
    }

    @Test
    void lateClickWithinGraceCorrectsItsMinuteLaterOneIsDropped() {
        send(click("c01", "i1", 5520931, "18:12:05"));
        send(click("c05", "i4", 5520931, "18:13:10"));                       // stream time 18:13:10
        send(click("c09", "i8", 5520931, "18:12:20"));                       // late, within the 2-minute grace
        assertThat(row(5520931, "18:12")).isEqualTo(new MinuteCounts(2, 0, 360_000));

        send(click("c10", "i9", 6100417, "18:16:00"));                       // stream time 18:16: [18:12, 18:13) closed
        send(click("c07", "i6", 5520931, "18:12:30"));                       // too late for the stream
        assertThat(row(5520931, "18:12")).isEqualTo(new MinuteCounts(2, 0, 360_000));
        assertThat(droppedRecords()).isEqualTo(1.0);
    }

    private double droppedRecords() {
        return driver.metrics().entrySet().stream()
                .filter(e -> e.getKey().name().equals("dropped-records-total"))
                .mapToDouble(e -> ((Number) e.getValue().metricValue()).doubleValue()).sum();
    }
}
