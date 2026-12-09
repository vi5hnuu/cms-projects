package com.example.filesync;

import java.util.List;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps the protocol's refusals to the status codes of article 307. */
@RestControllerAdvice
class Errors {
    @ExceptionHandler
    ResponseEntity<Map<String, List<String>>> missing(CommitService.MissingBlocksException e) {
        return ResponseEntity.status(422).body(Map.of("missing", e.missing));
    }

    @ExceptionHandler
    ResponseEntity<Map<String, Integer>> conflict(CommitService.ConflictException e) {
        return ResponseEntity.status(409).body(Map.of("current_rev", e.currentRev));
    }

    @ExceptionHandler
    ResponseEntity<Map<String, String>> pathTaken(DuplicateKeyException e) {
        return ResponseEntity.status(409).body(Map.of("error", "path taken (names compare case-insensitively)"));
    }

    @ExceptionHandler
    ResponseEntity<Map<String, String>> badBlock(Blocks.BadBlockException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler
    ResponseEntity<Map<String, String>> noFile(CommitService.NoSuchFileException e) {
        return ResponseEntity.status(404).body(Map.of("error", e.getMessage()));
    }
}
