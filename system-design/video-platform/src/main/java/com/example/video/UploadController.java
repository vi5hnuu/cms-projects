package com.example.video;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The upload API from article 304: create, part URLs in batches, progress (resume), complete. */
@RestController
class UploadController {
    private final UploadService uploads;

    UploadController(UploadService uploads) {
        this.uploads = uploads;
    }

    record CreateUpload(String filename, long sizeBytes) {}

    record Created(String uploadId, String videoId, int partSize, int parts, String partUrls) {}

    record Progress(String uploadId, String status, int parts, List<Integer> received) {}

    record Completed(String videoId, String status) {}

    @PostMapping("/v1/uploads")
    ResponseEntity<Created> create(@RequestBody CreateUpload req) {
        Upload u = uploads.create(req.filename(), req.sizeBytes());
        String batch = "/v1/uploads/" + u.uploadId() + "/parts?from=1&count=" + UploadService.MAX_BATCH;
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new Created(u.uploadId(), u.videoId(), u.partSize(), u.parts(), batch));
    }

    @GetMapping("/v1/uploads/{id}/parts")
    Map<String, List<PartUrl>> partUrls(@PathVariable String id, @RequestParam(defaultValue = "1") int from,
                                        @RequestParam(defaultValue = "20") int count) {
        Upload u = find(id);
        if (from < 1 || count < 1 || count > UploadService.MAX_BATCH)
            throw new ApiException(HttpStatus.BAD_REQUEST, "bad-request", "from >= 1, count 1.." + UploadService.MAX_BATCH);
        return Map.of("part_urls", uploads.partUrls(u, from, count));
    }

    @GetMapping("/v1/uploads/{id}")
    Progress progress(@PathVariable String id) {
        Upload u = find(id);
        return new Progress(u.uploadId(), u.status(), u.parts(), uploads.receivedParts(u));
    }

    @PostMapping("/v1/uploads/{id}:complete")
    ResponseEntity<Completed> complete(@PathVariable String id) {
        return ResponseEntity.accepted().body(new Completed(uploads.complete(find(id)), "processing"));
    }

    private Upload find(String id) {
        return uploads.find(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not-found", "no upload " + id));
    }
}
