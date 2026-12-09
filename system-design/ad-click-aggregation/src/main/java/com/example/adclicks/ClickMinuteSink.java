package com.example.adclicks;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.Deserializer;
import org.apache.kafka.streams.kstream.Windowed;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes click_minute.updates into click_minute. It reads with isolation.level=read_committed, so rows from
 * an aggregator transaction that aborted (a crash) are never seen. Each row is a full value, and
 * version = the update's offset: a newer update replaces the row, a re-read of the same or an older update
 * (after a sink restart) changes nothing. PostgreSQL's conditional upsert plays ClickHouse's
 * ReplacingMergeTree(version) here.
 */
@Component
public class ClickMinuteSink {
    /** Taken by the sink and the daily close, so no stream row slips into a day while it is being closed. */
    static final long CLOSE_LOCK = 330;

    private final Deserializer<Windowed<MinuteKey>> keys = ClickTopology.windowedKeySerde().deserializer();
    private final JdbcClient db;
    private final TransactionTemplate tx;

    ClickMinuteSink(JdbcClient db, TransactionTemplate tx) {
        this.db = db;
        this.tx = tx;
    }

    @KafkaListener(topics = "click_minute.updates", groupId = "click-minute-sink")
    void onUpdate(ConsumerRecord<byte[], byte[]> record) {
        Windowed<MinuteKey> key = keys.deserialize(record.topic(), record.key());
        write(key.key(), key.window().startTime(), Json.read(record.value(), MinuteCounts.class), record.offset());
    }

    /** Returns true if the row was inserted or replaced. */
    public boolean write(MinuteKey k, Instant minute, MinuteCounts counts, long version) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            db.sql("SELECT pg_advisory_xact_lock(?)").param(CLOSE_LOCK).query().singleRow();
            int changed = db.sql("""
                    INSERT INTO click_minute (ad_id, minute, country, device, clicks, invalid_clicks, spend_micros, version)
                    SELECT ?, ?, ?, ?, ?, ?, ?, ?
                    WHERE NOT EXISTS (SELECT 1 FROM day_close WHERE day = ?)   -- a closed day is never edited
                    ON CONFLICT (ad_id, minute, country, device) DO UPDATE
                    SET clicks = EXCLUDED.clicks, invalid_clicks = EXCLUDED.invalid_clicks,
                        spend_micros = EXCLUDED.spend_micros, version = EXCLUDED.version
                    WHERE click_minute.version < EXCLUDED.version""")
                    .params(k.adId(), Timestamp.from(minute), k.country(), k.device(), counts.clicks(),
                            counts.invalidClicks(), counts.spendMicros(), version,
                            LocalDate.ofInstant(minute, ZoneOffset.UTC))
                    .update();
            return changed == 1;
        }));
    }
}
