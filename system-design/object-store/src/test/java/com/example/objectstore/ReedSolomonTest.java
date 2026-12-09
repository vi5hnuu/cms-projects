package com.example.objectstore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ReedSolomonTest {
    private final ReedSolomon codec = new ReedSolomon(4, 2);

    @Test
    void matchesArticle339Program() {
        byte[][] c = codec.encode("harbour.jpg, 06:12, first light over the breakwater".getBytes(StandardCharsets.US_ASCII));
        assertThat(new String(c[0], StandardCharsets.US_ASCII)).isEqualTo("harbour.jpg, ");   // systematic: d1 is the data
        assertThat(HexFormat.of().formatHex(c[4])).startsWith("e41216547bca4268d3d3818bb6");
        assertThat(HexFormat.of().formatHex(c[5])).startsWith("3d48002237f7bc59c9b42d6697");
    }

    @Test
    void anyFourOfSixRebuildTheData() {
        byte[] segment = new byte[1001];   // not a multiple of k: the last data chunk is padded
        new Random(339).nextBytes(segment);
        byte[][] stored = codec.encode(segment);
        int patterns = 0;
        for (int a = 0; a < 6; a++) {
            for (int b = a + 1; b < 6; b++) {
                byte[][] survivors = stored.clone();
                survivors[a] = null;
                survivors[b] = null;
                byte[][] data = codec.decodeData(survivors);
                for (int i = 0; i < 4; i++) assertThat(data[i]).isEqualTo(stored[i]);
                patterns++;
            }
        }
        assertThat(patterns).isEqualTo(15);
    }

    @Test
    void threeLostChunksCannotBeRebuilt() {
        byte[][] stored = codec.encode(new byte[100]);
        stored[0] = null;
        stored[3] = null;
        stored[5] = null;
        assertThatThrownBy(() -> codec.decodeData(stored)).hasMessageContaining("only 3 chunks survive");
    }
}
