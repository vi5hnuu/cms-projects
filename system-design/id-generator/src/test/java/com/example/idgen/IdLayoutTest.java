package com.example.idgen;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class IdLayoutTest {
    @Test
    void decodesTheArticleExample() {
        assertThat(IdLayout.decode(119738991108444167L)).isEqualTo(
                new IdLayout.Decoded("119738991108444167", "2026-11-27T10:00:00.123Z", 1, 5, 7));
    }

    @Test
    void encodeAndDecodeAgree() {
        long ms = Instant.parse("2026-11-27T10:00:00.123Z").toEpochMilli() - IdLayout.EPOCH_MS;
        int worker = IdLayout.worker(1, 5);
        assertThat(worker).isEqualTo(133);
        assertThat((ms << 22) | ((long) worker << 12) | 7).isEqualTo(119738991108444167L);
    }

    @Test
    void theLayoutLastsUntil2095() {
        long maxMs = (1L << 41) - 1;
        assertThat(IdLayout.decode((maxMs << 22) | 0x3FFFFF).time()).startsWith("2095-09");
    }
}
