package com.example.collab;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The op log in PostgreSQL: ownership by epoch, the gap-free batch append, snapshots, and opening a document
 * as the newest snapshot plus the updates stored after it.
 */
@Component
public class UpdateLog {
    public record Stored(long seq, String author, String cid, CrdtUpdate update) {}

    /** A document as stored: its state at seq, the snapshot it started from and how many updates were replayed. */
    public record Loaded(CrdtDoc doc, long seq, long epoch, long snapshotSeq, int replayed) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    public UpdateLog(JdbcClient jdbc, TransactionTemplate tx, JsonMapper json) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.json = json;
    }

    /**
     * Takes the document: raises owner_epoch and returns the new value. From now on appends with any older
     * epoch match no row. Takes the documents row lock, so it waits for an append in flight to commit.
     */
    public Optional<Long> claimOwnership(String docId) {
        return jdbc.sql("UPDATE documents SET owner_epoch = owner_epoch + 1 WHERE doc_id = ? RETURNING owner_epoch")
                .param(docId).query(Long.class).optional();
    }

    /** Returned instead of a seq when a client update ID is reused with a different body. */
    public static final long MISMATCH = 0;

    /**
     * Stores a batch in one transaction and returns each update's seq, in order. An update whose
     * (author, client update ID) is already stored is a resend: it gets its old seq and is not stored again,
     * or MISMATCH if its body differs from the stored one (payloads are canonical JSON, so equal edits are
     * equal strings). Throws StaleEpochException, storing nothing, if epoch no longer owns the document.
     */
    public List<Long> appendBatch(String docId, long epoch, List<Pending> batch) {
        return tx.execute(status -> {
            record Slot(long seq, String payload) {}
            Map<String, Slot> byKey = new HashMap<>();          // author + cid -> where it is (or will be) stored
            List<Pending> fresh = new ArrayList<>();
            for (Pending p : batch) {
                String key = key(p);
                if (byKey.containsKey(key)) continue;            // the same cid twice in one batch
                byKey.put(key, jdbc.sql("""
                        SELECT seq, payload FROM doc_updates WHERE doc_id = ? AND author_id = ? AND client_update_id = ?""")
                        .params(docId, p.sender().user(), p.cid())
                        .query((rs, i) -> new Slot(rs.getLong(1), rs.getString(2))).optional()
                        .orElseGet(() -> { fresh.add(p); return null; }));
            }
            // Claim the next fresh.size() positions, only while this epoch still owns the document.
            Long latest = jdbc.sql("""
                    UPDATE documents SET latest_seq = latest_seq + ?
                    WHERE doc_id = ? AND owner_epoch = ? RETURNING latest_seq""")
                    .params(fresh.size(), docId, epoch).query(Long.class).optional()
                    .orElseThrow(() -> new StaleEpochException(docId, epoch));
            long seq = latest - fresh.size();
            for (Pending p : fresh) {
                seq++;
                String payload = payload(p);
                jdbc.sql("INSERT INTO doc_updates VALUES (?, ?, ?, ?, ?, ?)")
                        .params(docId, seq, p.sender().user(), p.cid(), epoch, payload).update();
                byKey.put(key(p), new Slot(seq, payload));
            }
            return batch.stream().map(p -> {
                Slot s = byKey.get(key(p));
                return s.payload().equals(payload(p)) ? s.seq() : MISMATCH;
            }).toList();
        });
    }

    private static String key(Pending p) {
        return p.sender().user() + "\u0000" + p.cid();
    }

    private String payload(Pending p) {
        return json.writeValueAsString(p.update().toJson());
    }

    /** The stored updates after seq, in order: a reconnecting client's catch-up, or replay on open. */
    public List<Stored> tail(String docId, long afterSeq) {
        return jdbc.sql("""
                SELECT seq, author_id, client_update_id, payload FROM doc_updates
                WHERE doc_id = ? AND seq > ? ORDER BY seq""")
                .params(docId, afterSeq)
                .query((rs, i) -> new Stored(rs.getLong(1), rs.getString(2), rs.getString(3),
                        CrdtUpdate.fromJson(json.readTree(rs.getString(4)))))
                .list();
    }

    /** Writing the same snapshot twice is harmless: the state after a given seq is the same on every owner. */
    public void saveSnapshot(String docId, long seq, CrdtDoc doc) {
        jdbc.sql("INSERT INTO doc_snapshots VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
                .params(docId, seq, json.writeValueAsString(doc.encode())).update();
    }

    /** Opening a document: the newest snapshot, then every update stored after it. Empty if there's no such document. */
    public Optional<Loaded> load(String docId) {
        Optional<Long> epoch = jdbc.sql("SELECT owner_epoch FROM documents WHERE doc_id = ?")
                .param(docId).query(Long.class).optional();
        if (epoch.isEmpty()) return Optional.empty();
        record Snapshot(long seq, String state) {}
        Snapshot snap = jdbc.sql("SELECT seq, state FROM doc_snapshots WHERE doc_id = ? ORDER BY seq DESC LIMIT 1")
                .param(docId).query((rs, i) -> new Snapshot(rs.getLong(1), rs.getString(2))).optional()
                .orElse(new Snapshot(0, null));
        CrdtDoc doc = snap.state() == null ? new CrdtDoc() : CrdtDoc.decode(json.readTree(snap.state()));
        long seq = snap.seq();
        List<Stored> tail = tail(docId, snap.seq());
        for (Stored s : tail) {
            doc.integrate(s.update());
            seq = s.seq();
        }
        return Optional.of(new Loaded(doc, seq, epoch.get(), snap.seq(), tail.size()));
    }
}
