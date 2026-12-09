package com.example.filesync;

import com.example.filesync.CommitService.CommitRequest;
import com.example.filesync.CommitService.Committed;
import com.example.filesync.Journal.Changes;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Step 3 of an upload (commit), and following a namespace's changes with a cursor. */
@RestController
class FileController {
    private final CommitService commits;
    private final Journal journal;

    FileController(CommitService commits, Journal journal) {
        this.commits = commits;
        this.journal = journal;
    }

    @PostMapping("/v1/namespaces/{ns}/files:commit")
    Committed commit(@PathVariable long ns, @RequestBody CommitRequest request) {
        return commits.commit(ns, request);
    }

    @GetMapping("/v1/namespaces/{ns}/changes")
    Changes changes(@PathVariable long ns, @RequestParam(defaultValue = "0") long cursor,
                    @RequestParam(defaultValue = "1000") int limit) {
        return journal.since(ns, cursor, Math.clamp(limit, 1, 1000));
    }
}
