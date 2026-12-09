package com.example.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import tools.jackson.databind.JsonNode;

/** Article 305, deep dive 1: pre-signed multipart uploads, resume, and completion that is safe to repeat. */
class UploadIT extends IntegrationTest {
    static final int SIZE = 12_000_000;                  // 3 parts: 5 MiB, 5 MiB, 1,514,240 bytes

    @Test
    void aDroppedPartIsFoundAndResentThenCompletionStartsProcessingOnce() throws Exception {
        byte[] file = randomBytes(SIZE, 1);
        JsonNode u = createUpload("wheel-truing.mp4", SIZE);
        String id = u.get("upload_id").asString(), videoId = u.get("video_id").asString();
        assertThat(u.get("parts").asInt()).isEqualTo(3);
        assertThat(videoId).matches("[A-Za-z0-9_-]{11}");

        List<String> urls = partUrls(u);
        assertThat(putPart(urls.get(0), part(file, 1))).isEqualTo(200);
        assertThat(putPart(urls.get(2), part(file, 3))).isEqualTo(200);   // the connection dropped during part 2

        // The client remembers nothing: it asks which parts storage has.
        assertThat(api("GET", "/v1/uploads/" + id, null).body().get("received").toString()).isEqualTo("[1,3]");
        Response early = api("POST", "/v1/uploads/" + id + ":complete", null);
        assertThat(early.status()).isEqualTo(409);
        assertThat(early.body().get("missing").toString()).isEqualTo("[2]");
        assertThat(video(videoId).get("status").asString()).isEqualTo("uploading");

        assertThat(putPart(urls.get(1), part(file, 2))).isEqualTo(200);
        assertThat(api("POST", "/v1/uploads/" + id + ":complete", null).status()).isEqualTo(202);
        assertThat(api("POST", "/v1/uploads/" + id + ":complete", null).status()).isEqualTo(202);   // a retry

        assertThat(video(videoId).get("status").asString()).isEqualTo("processing");
        assertThat(jobs(videoId, "%")).isEqualTo(1);                         // one probe job: the workflow started once
        assertThat(storage.s3.headObject(b -> b.bucket(Storage.ORIGINALS).key(videoId)).contentLength()).isEqualTo(SIZE);
    }

    @Test
    void concurrentCompletionsStartOneWorkflow() throws Exception {
        byte[] file = randomBytes(SIZE, 2);
        JsonNode u = createUpload("a.mp4", SIZE);
        List<String> urls = partUrls(u);
        for (int n = 1; n <= 3; n++) putPart(urls.get(n - 1), part(file, n));
        String path = "/v1/uploads/" + u.get("upload_id").asString() + ":complete";

        List<Integer> statuses = concurrently(8, () -> api("POST", path, null).status());

        // Each call either completes the upload or finds it completed (storage: no such upload, object there).
        assertThat(statuses).containsOnly(202);
        assertThat(jobs(u.get("video_id").asString(), "%")).isEqualTo(1);
    }

    @Test
    void completionAfterACrashBetweenStorageAndDatabaseStillSucceeds() throws Exception {
        byte[] file = randomBytes(SIZE, 3);
        JsonNode u = createUpload("b.mp4", SIZE);
        List<String> urls = partUrls(u);
        for (int n = 1; n <= 3; n++) putPart(urls.get(n - 1), part(file, n));
        Upload upload = uploads.find(u.get("upload_id").asString()).orElseThrow();

        // The API called CompleteMultipartUpload and crashed before its transaction:
        var parts = storage.s3.listParts(b -> b.bucket(Storage.ORIGINALS).key(upload.videoId()).uploadId(upload.storageUploadId()))
                .parts().stream().map(p -> CompletedPart.builder().partNumber(p.partNumber()).eTag(p.eTag()).build()).toList();
        storage.s3.completeMultipartUpload(b -> b.bucket(Storage.ORIGINALS).key(upload.videoId())
                .uploadId(upload.storageUploadId()).multipartUpload(m -> m.parts(parts)));
        assertThat(video(upload.videoId()).get("status").asString()).isEqualTo("uploading");

        // The app's retry: storage no longer knows the upload, but the object has the declared size.
        assertThat(api("POST", "/v1/uploads/" + upload.uploadId() + ":complete", null).status()).isEqualTo(202);
        assertThat(video(upload.videoId()).get("status").asString()).isEqualTo("processing");
        assertThat(jobs(upload.videoId(), "probe")).isEqualTo(1);
    }

    @Test
    void partsThatDontAddUpToTheDeclaredSizeAreRejected() throws Exception {
        byte[] file = randomBytes(SIZE, 4);
        JsonNode u = createUpload("c.mp4", SIZE);
        List<String> urls = partUrls(u);
        putPart(urls.get(0), part(file, 1));
        putPart(urls.get(1), part(file, 2));
        putPart(urls.get(2), randomBytes(3_000_000, 5));                   // a bigger last part than declared

        Response r = api("POST", "/v1/uploads/" + u.get("upload_id").asString() + ":complete", null);
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.body().get("detail").asString()).isEqualTo("parts add up to 13485760 bytes, declared 12000000");
        assertThat(jobs(u.get("video_id").asString(), "%")).isZero();
    }

    @Test
    void aPartUrlOpensExactlyOnePart() throws Exception {
        JsonNode u = createUpload("d.mp4", SIZE);
        String part1 = partUrls(u).getFirst();
        assertThat(part1).contains("partNumber=1");

        // Pointing part 1's signature at part 2 breaks the signature; so does a request without one.
        assertThat(putPart(part1.replace("partNumber=1", "partNumber=2"), new byte[] {1})).isEqualTo(403);
        assertThat(putPart(part1.substring(0, part1.indexOf('?')) + "?partNumber=1&uploadId=x", new byte[] {1})).isEqualTo(403);
        assertThat(putPart(part1, new byte[] {1})).isEqualTo(200);
    }

    @Test
    void sizeOverTheLimitIsRefusedBeforeAnythingIsCreated() throws Exception {
        Response r = api("POST", "/v1/uploads", "{\"filename\":\"huge.mp4\",\"size_bytes\":50000000001}");
        assertThat(r.status()).isEqualTo(400);
    }

    static <T> List<T> concurrently(int n, Callable<T> task) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) futures.add(pool.submit(() -> {
                go.await();
                return task.call();
            }));
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) results.add(f.get());
            return results;
        }
    }
}
