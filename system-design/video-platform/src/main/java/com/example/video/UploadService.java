package com.example.video;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.ListPartsResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.model.Part;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedUploadPartRequest;

/**
 * Resumable uploads straight to object storage (article 305, deep dive 1). The API never sees a video byte:
 * it creates the multipart upload, signs part URLs, asks storage which parts arrived, and completes it.
 */
@Service
public class UploadService {
    /** S3's minimum part size. The article uses 16 MiB; 5 MiB lets a small test file have several parts. */
    public static final int PART_SIZE = 5 * 1024 * 1024;
    static final long MAX_SIZE = 50_000_000_000L;              // 50 GB, article 304
    static final int MAX_BATCH = 20;

    private final Storage storage;
    private final S3Presigner presigner;
    private final String originalsBucket = Storage.ORIGINALS;
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final JobQueue jobs;
    private final Clock clock;

    UploadService(Storage storage, JdbcClient db, TransactionTemplate tx, JobQueue jobs, Clock clock) {
        this.storage = storage;
        this.presigner = storage.presigner;
        this.db = db;
        this.tx = tx;
        this.jobs = jobs;
        this.clock = clock;
    }

    /** Step 1: reserve the video ID, start the multipart upload, remember both. */
    public Upload create(String filename, long sizeBytes) {
        if (filename == null || filename.isBlank()) throw badRequest("filename is required");
        if (sizeBytes <= 0 || sizeBytes > MAX_SIZE) throw badRequest("size_bytes must be 1.." + MAX_SIZE);
        int parts = (int) ((sizeBytes + PART_SIZE - 1) / PART_SIZE);
        String videoId = Ids.videoId();
        String storageUploadId = storage.s3.createMultipartUpload(b -> b.bucket(originalsBucket).key(videoId)
                .contentType("video/mp4")).uploadId();
        Upload u = new Upload(Ids.uploadId(), videoId, storageUploadId, sizeBytes, PART_SIZE, parts, "open");
        tx.executeWithoutResult(s -> {
            db.sql("INSERT INTO videos (id, title, status, created_at) VALUES (?, ?, 'uploading', ?)")
                    .params(videoId, filename, OffsetDateTime.now(clock)).update();
            db.sql("""
                    INSERT INTO uploads (upload_id, video_id, storage_upload_id, size_bytes, part_size, parts, status, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, 'open', ?)""")
                    .params(u.uploadId(), videoId, storageUploadId, sizeBytes, PART_SIZE, parts,
                            OffsetDateTime.now(clock)).update();
        });
        return u;
    }

    public Optional<Upload> find(String uploadId) {
        return db.sql("SELECT upload_id, video_id, storage_upload_id, size_bytes, part_size, parts, status FROM uploads WHERE upload_id = ?")
                .param(uploadId).query(Upload.class).optional();
    }

    // UploadService: pre-sign PUT URLs for parts [from, from + count). Signing is local: no call to storage.
    public List<PartUrl> partUrls(Upload u, int from, int count) {
        List<PartUrl> urls = new ArrayList<>();
        for (int n = from; n < Math.min(from + count, u.parts() + 1); n++) {
            UploadPartRequest part = UploadPartRequest.builder()
                    .bucket(originalsBucket).key(u.videoId())
                    .uploadId(u.storageUploadId()).partNumber(n).build();
            PresignedUploadPartRequest signed = presigner.presignUploadPart(p -> p
                    .signatureDuration(Duration.ofHours(1)).uploadPartRequest(part));
            urls.add(new PartUrl(n, signed.url().toString()));
        }
        return urls;
    }

    /** Steps 3 and 4: which parts has storage got? The client keeps no state; it asks after any interruption. */
    public List<Integer> receivedParts(Upload u) {
        if (u.status().equals("complete")) return allParts(u);
        return List.copyOf(listParts(u).keySet());
    }

    /**
     * Step 5: completion, safe to call any number of times, also after a crash between storage's
     * CompleteMultipartUpload and our transaction. Returns the video ID.
     */
    public String complete(Upload u) {
        if (!u.status().equals("complete")) {
            try {
                Map<Integer, Part> parts = listParts(u);
                List<Integer> missing = allParts(u).stream().filter(n -> !parts.containsKey(n)).toList();
                if (!missing.isEmpty())
                    throw new ApiException(HttpStatus.CONFLICT, "missing-parts",
                            missing.size() + " of " + u.parts() + " parts have not arrived", Map.of("missing", missing));
                long total = parts.values().stream().mapToLong(Part::size).sum();
                if (total != u.sizeBytes() || parts.size() != u.parts())
                    throw new ApiException(HttpStatus.CONFLICT, "size-mismatch",
                            "parts add up to " + total + " bytes, declared " + u.sizeBytes());
                storage.s3.completeMultipartUpload(b -> b.bucket(originalsBucket).key(u.videoId())
                        .uploadId(u.storageUploadId())
                        .multipartUpload(m -> m.parts(parts.values().stream()
                                .map(p -> CompletedPart.builder().partNumber(p.partNumber()).eTag(p.eTag()).build())
                                .toList())));
            } catch (NoSuchUploadException gone) {
                // Storage no longer knows the upload. If the object is there with the declared size, an
                // earlier call completed it and crashed before our transaction: carry on with that.
                if (!originalHasDeclaredSize(u))
                    throw new ApiException(HttpStatus.CONFLICT, "upload-gone", "storage has no such upload");
            }
        }
        tx.executeWithoutResult(s -> {
            db.sql("UPDATE uploads SET status = 'complete' WHERE upload_id = ?").param(u.uploadId()).update();
            // Does nothing the second time; the probe job's unique name makes the start idempotent too.
            db.sql("UPDATE videos SET status = 'processing' WHERE id = ? AND status = 'uploading'")
                    .param(u.videoId()).update();
            jobs.start(u.videoId());
        });
        return u.videoId();
    }

    /** ListParts, page by page (at most 1,000 parts per page). */
    private Map<Integer, Part> listParts(Upload u) {
        Map<Integer, Part> parts = new TreeMap<>();
        Integer marker = null;
        while (true) {
            Integer from = marker;
            ListPartsResponse page = storage.s3.listParts(b -> b.bucket(originalsBucket).key(u.videoId())
                    .uploadId(u.storageUploadId()).partNumberMarker(from));
            page.parts().forEach(p -> parts.put(p.partNumber(), p));
            if (!Boolean.TRUE.equals(page.isTruncated())) return parts;
            marker = page.nextPartNumberMarker();
        }
    }

    private boolean originalHasDeclaredSize(Upload u) {
        try {
            return storage.s3.headObject(b -> b.bucket(originalsBucket).key(u.videoId())).contentLength() == u.sizeBytes();
        } catch (S3Exception e) {
            if (e.statusCode() != 404) throw e;
            return false;
        }
    }

    private static List<Integer> allParts(Upload u) {
        List<Integer> all = new ArrayList<>();
        for (int n = 1; n <= u.parts(); n++) all.add(n);
        return all;
    }

    private static ApiException badRequest(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "bad-request", detail);
    }
}
