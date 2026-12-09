package com.example.objectstore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.zip.CRC32C;
import org.junit.jupiter.api.Test;

/** Bytes first, metadata last: the metadata commit is the one moment an object becomes visible (338). */
class CommitLastIT extends IntegrationTest {

    @Test
    void bytesReachTheNodesBeforeTheKeyExists() throws Exception {
        byte[] body = randomBytes(4 * SEGMENT, 1);
        Set<ObjectId> before = idsOnNodes();
        CountDownLatch resume = new CountDownLatch(1);
        CompletableFuture<HttpResponse<String>> upload = putStream("0306-harbour.jpg", () -> StagedBody.pausedAt(body, 2 * SEGMENT, resume));

        ObjectId inFlight = await().until(() -> newIdOnEveryNode(before), id -> id != null);
        assertThat(get("0306-harbour.jpg").statusCode()).isEqualTo(404);      // segments stored, nothing visible

        resume.countDown();
        assertThat(upload.join().statusCode()).isEqualTo(200);
        assertThat(objectIdOf("0306-harbour.jpg")).isEqualTo(inFlight);
        assertThat(get("0306-harbour.jpg").body()).isEqualTo(body);
    }

    @Test
    void readersSeeTheOldVersionUntilTheOverwriteCommits() throws Exception {
        byte[] v1 = randomBytes(3 * SEGMENT, 2);
        byte[] v2 = randomBytes(3 * SEGMENT, 3);
        put("report.pdf", v1);
        CountDownLatch resume = new CountDownLatch(1);
        Set<ObjectId> before = idsOnNodes();
        CompletableFuture<HttpResponse<String>> upload = putStream("report.pdf", () -> StagedBody.pausedAt(v2, 2 * SEGMENT, resume));
        await().until(() -> newIdOnEveryNode(before), id -> id != null);

        assertThat(get("report.pdf").body()).isEqualTo(v1);                     // the whole old version, not a mix
        resume.countDown();
        assertThat(upload.join().statusCode()).isEqualTo(200);
        assertThat(get("report.pdf").body()).isEqualTo(v2);
    }

    @Test
    void aBadChecksumCommitsNothingAndLeavesOnlyOrphanBytes() throws Exception {
        byte[] body = randomBytes(SEGMENT + 10, 4);
        Set<ObjectId> before = idsOnNodes();

        HttpResponse<String> bad = put("x.bin", body, "x-amz-checksum-crc32c", "AAAAAA==");
        assertThat(bad.statusCode()).isEqualTo(400);
        assertThat(bad.body()).contains("BadDigest");
        assertThat(get("x.bin").statusCode()).isEqualTo(404);
        Set<ObjectId> orphans = new HashSet<>(idsOnNodes());
        orphans.removeAll(before);
        assertThat(orphans).hasSize(1);                                          // written, never referenced

        HttpResponse<String> good = put("x.bin", body, "x-amz-checksum-crc32c", crc32c(body),
                "Content-Type", "application/x-www-form-urlencoded");   // bytes are bytes, never parsed as a form
        assertThat(good.statusCode()).isEqualTo(200);
        assertThat(good.headers().firstValue("x-amz-checksum-crc32c")).contains(crc32c(body));
    }

    @Test
    void ifNoneMatchLetsExactlyOneOfTenRacingUploadsWin() {
        List<byte[]> bodies = new ArrayList<>();
        List<CompletableFuture<HttpResponse<String>>> uploads = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            bodies.add(randomBytes(SEGMENT / 2, 100 + i));
            uploads.add(putAsync("0306-harbour.jpg", bodies.get(i), "If-None-Match", "*"));
        }
        List<Integer> codes = uploads.stream().map(u -> u.join().statusCode()).toList();
        assertThat(codes).filteredOn(c -> c == 200).hasSize(1);
        assertThat(codes).filteredOn(c -> c == 412).hasSize(9);

        int winner = codes.indexOf(200);
        HttpResponse<byte[]> stored = get("0306-harbour.jpg");
        assertThat(stored.body()).isEqualTo(bodies.get(winner));
        assertThat(stored.headers().firstValue("ETag")).isEqualTo(uploads.get(winner).join().headers().firstValue("ETag"));
    }

    @Test
    void ifMatchOnlyReplacesTheVersionTheClientRead() {
        byte[] v1 = randomBytes(1000, 5);
        byte[] v2 = randomBytes(1000, 6);
        String etag = put("profile.json", v1).headers().firstValue("ETag").orElseThrow();

        assertThat(put("profile.json", v2, "If-Match", "\"0123456789abcdef0123456789abcdef\"").statusCode()).isEqualTo(412);
        assertThat(get("profile.json").body()).isEqualTo(v1);
        assertThat(put("profile.json", v2, "If-Match", etag).statusCode()).isEqualTo(200);
        assertThat(get("profile.json").body()).isEqualTo(v2);
    }

    private static ObjectId newIdOnEveryNode(Set<ObjectId> before) throws Exception {
        for (ObjectId id : idsOnNodes()) {
            if (!before.contains(id) && onEveryNode(id)) return id;
        }
        return null;
    }

    private static String crc32c(byte[] body) {
        CRC32C crc = new CRC32C();
        crc.update(body);
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
    }
}
