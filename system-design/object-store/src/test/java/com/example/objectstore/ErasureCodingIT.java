package com.example.objectstore;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** RS 4+2 over six nodes, a segment acknowledged with k + 1 = 5 durable chunks, CRC32C on every chunk (339). */
class ErasureCodingIT extends IntegrationTest {
    private final byte[] body = randomBytes(3 * SEGMENT + 12_345, 339);   // four segments, the last one short

    @Test
    void anyTwoNodesDownStillReturnsTheExactBytes() throws Exception {
        put("0306-trail.mp4", body);
        int patterns = 0;
        for (int a = 0; a < 6; a++) {
            for (int b = a + 1; b < 6; b++) {
                LocalDataNodes.stop(a);
                LocalDataNodes.stop(b);
                assertThat(get("0306-trail.mp4").body()).as("nodes %d and %d down", a, b).isEqualTo(body);
                LocalDataNodes.startAll();
                patterns++;
            }
        }
        assertThat(patterns).isEqualTo(15);
    }

    @Test
    void threeNodesDownIsAServiceErrorNotWrongData() {
        put("0306-trail.mp4", body);
        LocalDataNodes.stop(0);
        LocalDataNodes.stop(2);
        LocalDataNodes.stop(4);
        HttpResponse<byte[]> r = get("0306-trail.mp4");
        assertThat(r.statusCode()).isEqualTo(503);
        assertThat(new String(r.body())).contains("only 3 of 6 chunks readable");
    }

    @Test
    void aPutWithOneNodeDownIsAcknowledgedWithAMarginOfOne() throws Exception {
        LocalDataNodes.stop(0);
        assertThat(put("0306-trail.mp4", body).statusCode()).isEqualTo(200);     // 5 of 6 chunks durable
        LocalDataNodes.startAll();                                               // node 0 is back, without the chunks

        LocalDataNodes.stop(1);
        assertThat(get("0306-trail.mp4").body()).isEqualTo(body);               // the margin: one more loss is fine
        LocalDataNodes.stop(2);
        assertThat(get("0306-trail.mp4").statusCode()).isEqualTo(503);          // a second one is not: repair matters
    }

    @Test
    void aPutWithTwoNodesDownIsRefusedAndCommitsNothing() {
        LocalDataNodes.stop(3);
        LocalDataNodes.stop(4);
        HttpResponse<String> r = put("0306-trail.mp4", body);
        assertThat(r.statusCode()).isEqualTo(503);
        assertThat(r.body()).contains("4 chunks durable");                     // k = 4 would have zero margin
        assertThat(get("0306-trail.mp4").statusCode()).isEqualTo(404);
    }

    @Test
    void aHungNodeCostsTheWriteDeadlineNotTheWholeTimeout() throws Exception {
        byte[] small = randomBytes(SEGMENT / 4, 7);
        LocalDataNodes.hang(5);                                                // accepts, never answers
        long start = System.nanoTime();
        assertThat(put("thumb.jpg", small).statusCode()).isEqualTo(200);
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        assertThat(took).isGreaterThanOrEqualTo(Duration.ofMillis(500)).isLessThan(Duration.ofMillis(1900));  // < 2 s node timeout
        assertThat(get("thumb.jpg").body()).isEqualTo(small);
    }

    @Test
    void aCorruptChunkIsRefusedByItsNodeAndReadAround() throws Exception {
        put("0306-trail.mp4", body);
        ObjectId id = objectIdOf("0306-trail.mp4");
        Path file = LocalDataNodes.chunkFile(1, id, 0);
        byte[] raw = Files.readAllBytes(file);
        raw[1000] ^= 0x10;                                                     // silent corruption on node 1
        Files.write(file, raw);

        assertThat(nodes.read(id, 0, 1).join()).isNull();                      // CRC32C mismatch: not served
        assertThat(get("0306-trail.mp4").body()).isEqualTo(body);              // parity fills in
    }
}
