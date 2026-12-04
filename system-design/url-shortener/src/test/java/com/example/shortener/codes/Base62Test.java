package com.example.shortener.codes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class Base62Test {
    @Test
    void encodesTheArticlesExamples() {
        // Article 287: 9,000,000,000 -> 009P558k, the largest code is ZZZZZZZZ = 62^8 - 1.
        assertThat(Base62.encode(9_000_000_000L, 8)).isEqualTo("009P558k");
        assertThat(Base62.decode("ZZZZZZZZ")).isEqualTo(218_340_105_584_895L);
        assertThat(Base62.decode("00000aZ9")).isEqualTo(42_231L);
        // Consecutive IDs give consecutive codes: the enumeration problem the permutation fixes.
        assertThat(Base62.encode(5_500_000_000L, 8)).isEqualTo("0060drfq");
        assertThat(Base62.encode(5_500_000_004L, 8)).isEqualTo("0060drfu");
    }

    @Test
    void roundTrips() {
        for (long n : new long[] {0, 1, 61, 62, 3_843, 1L << 40, Base62.SPACE - 1}) {
            assertThat(Base62.decode(Base62.encode(n, 8))).isEqualTo(n);
        }
        assertThatThrownBy(() -> Base62.encode(Base62.SPACE, 8)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void generatedShapeIsExactlyEightLettersAndDigits() {
        assertThat(Base62.isGeneratedShape("aZ3kP9qL")).isTrue();
        assertThat(Base62.isGeneratedShape("sale2027")).isTrue();      // so it can't be an alias
        assertThat(Base62.isGeneratedShape("spring-menu")).isFalse();
        assertThat(Base62.isGeneratedShape("sale-202")).isFalse();
        assertThat(Base62.isGeneratedShape("aZ3kP9q")).isFalse();
    }
}
