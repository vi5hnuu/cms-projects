package com.example.collab;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Read-only view of a document from the op log (snapshot + tail), without taking ownership. */
@RestController
class DocumentController {
    record View(String doc, String text, long seq, long owner_epoch, long snapshot_seq, int replayed) {}

    private final UpdateLog log;

    DocumentController(UpdateLog log) {
        this.log = log;
    }

    @GetMapping("/v1/documents/{id}")
    ResponseEntity<View> get(@PathVariable String id) {
        return log.load(id)
                .map(l -> ResponseEntity.ok(new View(id, l.doc().text(), l.seq(), l.epoch(), l.snapshotSeq(), l.replayed())))
                .orElse(ResponseEntity.notFound().build());
    }
}
