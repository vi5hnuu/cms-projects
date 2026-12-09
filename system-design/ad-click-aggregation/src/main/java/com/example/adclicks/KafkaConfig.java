package com.example.adclicks;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.streams.StreamsBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafkaStreams;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Topics and the Kafka Streams aggregator. One partition each keeps the demo's stream time a single clock;
 * production runs 96 partitions of clicks.raw (article 329). Never add partitions to click_minute.updates:
 * the sink's version is the record offset, which only grows within one partition (article 330).
 * Both topics use the broker's clock as record timestamp, so retention counts from arrival even when the
 * clicks are days old (the demo's are); the event time travels in the payload ({@link ClickTimestamps}).
 */
@Configuration
@EnableKafkaStreams
class KafkaConfig {
    @Bean
    NewTopic clicksRaw() {
        return TopicBuilder.name("clicks.raw").partitions(1).replicas(1)
                .config("message.timestamp.type", "LogAppendTime").build();
    }

    @Bean
    NewTopic clickMinuteUpdates() {
        return TopicBuilder.name("click_minute.updates").partitions(1).replicas(1)
                .config("message.timestamp.type", "LogAppendTime").build();
    }

    @Autowired
    void aggregator(StreamsBuilder builder) {
        new ClickTopology().build(builder);
    }
}
