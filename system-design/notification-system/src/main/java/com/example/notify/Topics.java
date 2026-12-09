package com.example.notify;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

/** The request log, one lane per channel and priority, and a dead-letter topic per channel (articles 293, 294). */
@Configuration
public class Topics {
    public static final String REQUESTS = "notify.requests";
    /** No sms.bulk: marketing texts are rare and go through sms.normal. */
    public static final List<String> LANES = List.of(
            "push.high", "push.normal", "push.bulk",
            "sms.high", "sms.normal",
            "email.high", "email.normal", "email.bulk");

    public static String lane(String channel, NotifyProperties.Priority priority) {
        String p = priority.name().toLowerCase();
        if (channel.equals("sms") && p.equals("bulk")) p = "normal";
        return channel + "." + p;
    }

    public static String deadLetters(String channel) {
        return channel + ".dlq";
    }

    @Bean
    KafkaAdmin.NewTopics allTopics() {
        List<NewTopic> all = new ArrayList<>();
        all.add(TopicBuilder.name(REQUESTS).partitions(3).build());   // keyed by user ID
        LANES.forEach(lane -> all.add(TopicBuilder.name(lane).partitions(2).build()));
        for (String channel : List.of("push", "sms", "email")) {
            all.add(TopicBuilder.name(deadLetters(channel))
                    .config("retention.ms", String.valueOf(Duration.ofDays(14).toMillis())).build());
        }
        return new KafkaAdmin.NewTopics(all.toArray(NewTopic[]::new));
    }
}
