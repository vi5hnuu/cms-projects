package com.example.adclicks;

import java.sql.Timestamp;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Copies every record of clicks.raw, resent copies included, into clicks_raw: the evidence the daily close
 * recounts. It reads Kafka directly, independent of the aggregator, so a bug there can't touch the archive.
 * (A stand-in for the Iceberg archive of article 329.) Keyed by (partition, offset): a redelivery after a
 * crash inserts nothing new; the committed offsets tell the close how far the archive is complete.
 */
@Component
class Archiver {
    static final String GROUP = "archiver";
    private final JdbcClient db;

    Archiver(JdbcClient db) {
        this.db = db;
    }

    @KafkaListener(topics = "clicks.raw", groupId = GROUP)
    void archive(ConsumerRecord<byte[], byte[]> record) {
        Click c = Json.read(record.value(), Click.class);
        db.sql("""
                INSERT INTO clicks_raw (kpartition, koffset, click_id, impression_id, ad_id, country, device,
                                        price_micros, event_time, invalid_reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (kpartition, koffset) DO NOTHING""")
                .params(record.partition(), record.offset(), c.clickId(), c.impressionId(), c.adId(), c.country(),
                        c.device(), c.priceMicros(), Timestamp.from(c.eventTime()), c.invalidReason())
                .update();
    }
}
