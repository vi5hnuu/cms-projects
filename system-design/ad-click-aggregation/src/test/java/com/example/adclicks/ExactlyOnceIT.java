package com.example.adclicks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.KafkaStreams;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.errors.StreamsUncaughtExceptionHandler.StreamThreadExceptionResponse;
import org.apache.kafka.streams.kstream.Windowed;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.kafka.KafkaContainer;

/**
 * The aggregator crashes in the middle of a transaction, a new stream thread replays from the last commit,
 * and a read_committed reader still sees every click counted exactly once. Its own broker, so the Spring
 * tests' aggregator never reads these clicks.
 */
class ExactlyOnceIT {
    private static final int CLICKS = 200;
    private static final KafkaContainer KAFKA = new KafkaContainer(Containers.KAFKA_IMAGE);

    @BeforeAll
    static void startKafka() throws Exception {
        KAFKA.start();
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            Map<String, String> arrivalTime = Map.of("message.timestamp.type", "LogAppendTime");   // as KafkaConfig
            admin.createTopics(List.of(new NewTopic("clicks.raw", 1, (short) 1).configs(arrivalTime),
                    new NewTopic("click_minute.updates", 1, (short) 1).configs(arrivalTime))).all().get();
        }
    }

    @AfterAll
    static void stopKafka() {
        KAFKA.stop();
    }

    @Test
    void crashMidTransactionCountsEveryClickOnce() throws Exception {
        // 200 clicks of one ad, 20 per minute over 10 minutes, all in order.
        Instant start = Instant.parse("2026-11-26T18:00:00Z");
        try (KafkaProducer<String, byte[]> producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.ACKS_CONFIG, "all"), new StringSerializer(), new ByteArraySerializer())) {
            for (int i = 0; i < CLICKS; i++) {
                Instant t = start.plusSeconds(3L * i);
                Click c = new Click("c" + i, "i" + i, 6100417, "DE", "desktop", 240_000, t, null, null);
                producer.send(new ProducerRecord<>("clicks.raw", c.impressionId(), Json.bytes(c)));
            }
        }

        // The counts serde fails once, while the aggregator is halfway through writing its output.
        AtomicInteger calls = new AtomicInteger();
        Serde<MinuteCounts> json = Json.serde(MinuteCounts.class);
        Serde<MinuteCounts> failingOnce = Serdes.serdeFrom((topic, value) -> {
            if (calls.incrementAndGet() == 150) throw new IllegalStateException("simulated crash");
            return json.serializer().serialize(topic, value);
        }, json.deserializer());

        StreamsBuilder builder = new StreamsBuilder();
        new ClickTopology(Json.serde(Click.class), failingOnce).build(builder);
        Properties props = new Properties();
        props.put(StreamsConfig.APPLICATION_ID_CONFIG, "eos-test");
        props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        props.put(StreamsConfig.PROCESSING_GUARANTEE_CONFIG, StreamsConfig.EXACTLY_ONCE_V2);
        props.put(StreamsConfig.DEFAULT_TIMESTAMP_EXTRACTOR_CLASS_CONFIG, ClickTimestamps.class);   // as application.yml
        props.put(StreamsConfig.WINDOW_STORE_CHANGE_LOG_ADDITIONAL_RETENTION_MS_CONFIG, 34_560_000_000L);
        props.put(StreamsConfig.STATESTORE_CACHE_MAX_BYTES_CONFIG, 0);   // one update per click
        props.put(StreamsConfig.COMMIT_INTERVAL_MS_CONFIG, 500);
        // The dead thread never leaves the group; a short session lets the rebalance happen sooner.
        props.put(StreamsConfig.consumerPrefix(ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG), 6000);
        props.put(StreamsConfig.STATE_DIR_CONFIG, Files.createTempDirectory("streams").toString());
        try (KafkaStreams streams = new KafkaStreams(builder.build(), props)) {
            // What a supervisor would do after a crash: start a new thread, which resumes from the last commit.
            streams.setUncaughtExceptionHandler(e -> StreamThreadExceptionResponse.REPLACE_THREAD);
            streams.start();

            List<ConsumerRecord<byte[], byte[]>> committed = new ArrayList<>();
            try (KafkaConsumer<byte[], byte[]> reader = consumer("read_committed")) {
                await().atMost(Duration.ofSeconds(90)).untilAsserted(() -> {
                    reader.poll(Duration.ofMillis(200)).forEach(committed::add);
                    assertThat(committed).hasSize(CLICKS);
                });
                assertThat(reader.poll(Duration.ofSeconds(3))).isEmpty();       // and nothing more
            }

            assertThat(calls.get()).isGreaterThan(150);                         // the crash did happen
            Map<Instant, Long> perMinute = new HashMap<>();
            var keys = ClickTopology.windowedKeySerde().deserializer();
            for (ConsumerRecord<byte[], byte[]> r : committed) {
                Windowed<MinuteKey> k = keys.deserialize(r.topic(), r.key());
                perMinute.put(k.window().startTime(), json.deserializer().deserialize(r.topic(), r.value()).clicks());
            }
            assertThat(perMinute).hasSize(10).allSatisfy((minute, clicks) -> assertThat(clicks).isEqualTo(20L));

            // A reader that ignores transactions also sees the aborted output of the crashed attempt.
            try (KafkaConsumer<byte[], byte[]> dirty = consumer("read_uncommitted")) {
                List<ConsumerRecord<byte[], byte[]>> all = new ArrayList<>();
                await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
                    dirty.poll(Duration.ofMillis(200)).forEach(all::add);
                    assertThat(all.size()).isGreaterThan(CLICKS);
                });
            }
        }
    }

    private static KafkaConsumer<byte[], byte[]> consumer(String isolation) {
        KafkaConsumer<byte[], byte[]> c = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "reader-" + isolation,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.ISOLATION_LEVEL_CONFIG, isolation),
                new ByteArrayDeserializer(), new ByteArrayDeserializer());
        c.subscribe(Set.of("click_minute.updates"));
        return c;
    }
}
