package com.example.adclicks;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.streams.processor.TimestampExtractor;

/**
 * Event time comes from the click itself. The topics stamp records with the broker's clock
 * (LogAppendTime), so Kafka's time-based retention follows arrival, not the click's own time.
 */
public class ClickTimestamps implements TimestampExtractor {
    @Override
    public long extract(ConsumerRecord<Object, Object> record, long partitionTime) {
        return record.value() instanceof Click c ? c.eventTime().toEpochMilli() : record.timestamp();
    }
}
