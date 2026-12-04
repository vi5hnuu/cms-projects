package com.example.shortener.clicks;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
class KafkaTopics {
    /** Keyed by code: all clicks of one link land on one partition, in order. */
    @Bean
    NewTopic clicksTopic() {
        return TopicBuilder.name(ClickBuffer.TOPIC).partitions(3).replicas(1).build();
    }
}
