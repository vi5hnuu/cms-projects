package com.example.shortener.codes;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CodePermutationTest {
    private final CodePermutation codes =
            new CodePermutation("demo key - the real one lives in a key management service");

    @Test
    void givesTheSameCodesAsTheArticlesPythonProgram() {
        // Article 287's runnable, same key: IDs 5,500,000,000..004.
        String[] expected = {"NvOChV7p", "RJ37EgNj", "BSqhJpcj", "Kf4s92S3", "qJHYqJw6"};
        for (int i = 0; i < expected.length; i++) {
            assertThat(Base62.encode(codes.permute(5_500_000_000L + i), 8)).isEqualTo(expected[i]);
        }
    }

    @Test
    void isOneToOneAndReversible() {
        Set<Long> seen = new HashSet<>();
        for (long id = 1; id <= 200_000; id++) {
            long n = codes.permute(id);
            assertThat(n).isBetween(0L, Base62.SPACE - 1);
            assertThat(codes.unpermute(n)).isEqualTo(id);
            seen.add(n);
        }
        assertThat(seen).hasSize(200_000);   // no two IDs share a code
    }

    @Test
    void consecutiveIdsDoNotGiveNeighbouringCodes() {
        String a = Base62.encode(codes.permute(1000), 8);
        String b = Base62.encode(codes.permute(1001), 8);
        assertThat(a.substring(0, 7)).isNotEqualTo(b.substring(0, 7));
    }

    @Test
    void anotherKeyGivesOtherCodes() {
        CodePermutation other = new CodePermutation("another key");
        assertThat(other.permute(5_500_000_000L)).isNotEqualTo(codes.permute(5_500_000_000L));
    }
}
