package com.example.objectstore;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ObjectIdTest {
    @Test
    void carriesItsBirthTimeAndIsNeverRepeated() {
        Instant now = Instant.parse("2026-03-06T06:12:00.123Z");
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        ObjectId a = ObjectId.random(clock);
        ObjectId b = ObjectId.random(clock);
        assertThat(a.bornAt()).isEqualTo(now);
        assertThat(a).isNotEqualTo(b);                       // same millisecond, still different IDs
        assertThat(a.uuid().version()).isEqualTo(7);
        assertThat(ObjectId.parse(a.toString())).isEqualTo(a);
    }
}
