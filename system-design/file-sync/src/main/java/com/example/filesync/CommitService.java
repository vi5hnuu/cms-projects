package com.example.filesync;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The commit protocol: a new version becomes visible only if every block it lists is stored (contents before
 * metadata) and the device edited the current revision (parent_rev). Everything happens in one transaction.
 */
@Service
public class CommitService {
    private final JdbcClient db;
    private final Blocks blocks;
    private final NamespaceHeads heads;
    private final Clock clock;
    private final Duration versionsKept;

    CommitService(JdbcClient db, Blocks blocks, NamespaceHeads heads, Clock clock,
                  @Value("${filesync.versions-kept}") Duration versionsKept) {
        this.db = db;
        this.blocks = blocks;
        this.heads = heads;
        this.clock = clock;
        this.versionsKept = versionsKept;
    }

    /** file_id null + parent_rev 0 creates a file; the server assigns its ID. */
    public record CommitRequest(String fileId, String path, int parentRev, List<String> blocks, String deviceId) {}

    public record Committed(String fileId, int rev, long seq) {}

    @Transactional
    public Committed commit(long ns, CommitRequest req) {
        Instant now = clock.instant();

        // 1. Contents before metadata. The existence check *is* a touch of every listed block, in this transaction:
        //    a block the collector already deleted is missing (422, upload it again); a block we touch first is
        //    locked until we commit, and the collector re-checks its fresh last_seen and keeps it.
        Set<String> found = blocks.touch(ns, req.blocks(), now);
        List<String> missing = req.blocks().stream().distinct().filter(h -> !found.contains(h)).toList();
        if (!missing.isEmpty()) throw new MissingBlocksException(missing);

        // 2. The parent revision detects concurrent edits: the row lock makes two commits on rev N queue up,
        //    and the second one sees rev N+1.
        String fileId = req.fileId();
        int current;
        if (fileId == null) {
            fileId = "f_" + db.sql("SELECT nextval('file_ids')").query(Long.class).single();
            current = 0;
        } else {
            current = db.sql("SELECT rev FROM files WHERE ns_id = ? AND file_id = ? FOR UPDATE")
                    .params(ns, fileId).query(Integer.class).optional()
                    .orElseThrow(() -> new NoSuchFileException(req.fileId()));
        }
        if (current != req.parentRev()) throw new ConflictException(current);
        int rev = current + 1;

        db.sql("""
                INSERT INTO files (ns_id, file_id, path, rev) VALUES (?, ?, ?, ?)
                ON CONFLICT (ns_id, file_id) DO UPDATE SET path = EXCLUDED.path, rev = EXCLUDED.rev""")
                .params(ns, fileId, req.path(), rev).update();       // a case-insensitive path clash fails here: 409
        db.sql("UPDATE revisions SET keep_until = ? WHERE ns_id = ? AND file_id = ? AND keep_until IS NULL")
                .params(Blocks.at(now.plus(versionsKept)), ns, fileId).update();   // the old version stays restorable
        db.sql("INSERT INTO revisions (ns_id, file_id, rev, size, block_list, device) VALUES (?, ?, ?, ?, ?, ?)")
                .params(ns, fileId, rev, blocks.sizeOf(ns, req.blocks()), req.blocks().toArray(String[]::new),
                        req.deviceId())
                .update();

        // 3. Take the namespace's order last, so its row lock is held as briefly as possible.
        long seq = db.sql("""
                INSERT INTO namespaces (ns_id, last_seq) VALUES (?, 1)
                ON CONFLICT (ns_id) DO UPDATE SET last_seq = namespaces.last_seq + 1
                RETURNING last_seq""")
                .param(ns).query(Long.class).single();
        db.sql("INSERT INTO journal (ns_id, seq, file_id, rev, path) VALUES (?, ?, ?, ?, ?)")
                .params(ns, seq, fileId, rev, req.path()).update();

        // Wake waiting devices only once the entry is durable (a stand-in for change data capture of the journal).
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                heads.advance(ns, seq);
            }
        });
        return new Committed(fileId, rev, seq);
    }

    /** 422: upload these blocks, then commit again. */
    public static class MissingBlocksException extends RuntimeException {
        final List<String> missing;

        MissingBlocksException(List<String> missing) {
            super("missing blocks " + missing);
            this.missing = missing;
        }
    }

    /** 409: the server has another revision; the device keeps its version as a conflicted copy. */
    public static class ConflictException extends RuntimeException {
        final int currentRev;

        ConflictException(int currentRev) {
            super("server has rev " + currentRev);
            this.currentRev = currentRev;
        }
    }

    public static class NoSuchFileException extends RuntimeException {
        NoSuchFileException(String fileId) {
            super("no file " + fileId);
        }
    }
}
