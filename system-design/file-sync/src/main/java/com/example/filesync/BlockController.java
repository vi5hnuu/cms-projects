package com.example.filesync;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Step 1 and 2 of an upload: ask which blocks the server lacks, then send only those. */
@RestController
class BlockController {
    private final Blocks blocks;
    private final Clock clock;

    BlockController(Blocks blocks, Clock clock) {
        this.blocks = blocks;
        this.clock = clock;
    }

    record CheckRequest(List<String> hashes) {}

    @PostMapping("/v1/namespaces/{ns}/blocks:check")
    Map<String, List<String>> check(@PathVariable long ns, @RequestBody CheckRequest request) {
        return Map.of("missing", blocks.missing(ns, request.hashes(), clock.instant()));
    }

    @PutMapping(path = "/v1/namespaces/{ns}/blocks/{hash}", consumes = "application/octet-stream")
    ResponseEntity<Void> put(@PathVariable long ns, @PathVariable String hash, @RequestBody byte[] data) {
        boolean created = blocks.put(ns, hash, data, clock.instant());
        return ResponseEntity.status(created ? 201 : 200).build();
    }
}
