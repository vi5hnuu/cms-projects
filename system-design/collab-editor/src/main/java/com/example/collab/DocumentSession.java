package com.example.collab;

import static com.example.collab.Frame.RejectCode.BAD_UPDATE;
import static com.example.collab.Frame.RejectCode.CLIENT_ID_TAKEN;
import static com.example.collab.Frame.RejectCode.NO_ACCESS;
import static com.example.collab.Frame.RejectCode.READ_ONLY;

import com.example.collab.Frame.Ack;
import com.example.collab.Frame.Joined;
import com.example.collab.Frame.Reject;
import com.example.collab.Frame.Update;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The owner of one open document. Every method below runs on this document's single thread (submit work
 * with execute), so there is one order and no locks. The document is in memory; the op log is the truth.
 */
public final class DocumentSession {
    private static final Logger log_ = LoggerFactory.getLogger(DocumentSession.class);

    private final String docId;
    private final long epoch;                  // our owner_epoch; every append is checked against it
    private final UpdateLog log;
    private final Members members;
    private CrdtDoc doc;                       // our merged copy, for joins and snapshots
    private final long flushDelayMs;
    private final int snapshotEvery;
    private final Runnable onAbandon;
    private final ScheduledExecutorService thread;
    private final List<Pending> pending = new ArrayList<>();
    private final List<Participant> participants = new ArrayList<>();
    private long seq;                          // last stored update
    private long snapshotSeq;
    private boolean flushScheduled;
    private boolean abandoned;

    DocumentSession(String docId, long epoch, UpdateLog.Loaded loaded, UpdateLog log, Members members,
                    long flushDelayMs, int snapshotEvery, Runnable onAbandon) {
        this.docId = docId;
        this.epoch = epoch;
        this.log = log;
        this.members = members;
        this.doc = loaded.doc();
        this.seq = loaded.seq();
        this.snapshotSeq = loaded.snapshotSeq();
        this.flushDelayMs = flushDelayMs;
        this.snapshotEvery = snapshotEvery;
        this.onAbandon = onAbandon;
        this.thread = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("doc-" + docId).factory());
    }

    /** Runs task on this document's thread. False once the session was abandoned. */
    boolean execute(Runnable task) {
        try {
            thread.execute(task);
            return true;
        } catch (RejectedExecutionException e) {
            return false;
        }
    }

    void join(Participant p, long haveSeq) {
        if (abandoned) { p.close("owner changed"); return; }
        Optional<Role> role = members.role(docId, p.user());
        if (role.isEmpty()) { p.send(Reject.of(null, NO_ACCESS)); return; }
        String clientId = p.clientIds().iterator().next();
        boolean inUse = participants.stream().anyMatch(q -> q.clientIds().contains(clientId));
        if (inUse || !members.registerClientId(clientId, p.user())) { p.send(Reject.of(null, CLIENT_ID_TAKEN)); return; }
        p.joined(role.get());
        flush();                               // our copy may hold accepted, not yet stored updates
        if (abandoned) { p.close("owner changed"); return; }
        if (haveSeq == 0) {
            p.send(new Joined(role.get(), seq, doc.encode(), List.of()));
        } else {
            List<Update> missed = log.tail(docId, haveSeq).stream()
                    .map(s -> new Update(s.seq(), s.author(), s.cid(), s.update().toJson())).toList();
            p.send(new Joined(role.get(), seq, null, missed));
        }
        participants.add(p);
    }

    void onUpdate(Participant p, ClientUpdate u) {
        if (abandoned || !participants.contains(p)) return;
        if (!p.role().canEdit()) { p.send(Reject.of(u.cid(), READ_ONLY)); return; }
        CrdtUpdate upd;
        try { upd = doc.validate(u.body(), p.clientIds()); }     // decodes; only this client's IDs
        catch (InvalidUpdateException e) { p.send(Reject.of(u.cid(), BAD_UPDATE)); return; }
        doc.integrate(upd);                                       // our copy; dropped if the append fails
        pending.add(new Pending(p, u.cid(), upd));                // stored by the next flush, milliseconds later
        if (!flushScheduled) {
            flushScheduled = true;
            thread.schedule(this::flush, flushDelayMs, TimeUnit.MILLISECONDS);
        }
    }

    /** Store first, then tell anyone: append the batch, then ack each sender and relay to everyone else. */
    void flush() {
        flushScheduled = false;
        if (abandoned || pending.isEmpty()) return;
        List<Long> seqs;
        try { seqs = log.appendBatch(docId, epoch, pending); }   // one commit; resends get their old seq
        catch (StaleEpochException e) { abandon(); return; }      // another server owns the document now
        catch (RuntimeException e) { abandon(); return; }         // database error or timeout: our copy may hold
                                                                  // unstored updates, so never serve it again
        boolean reload = false;
        for (int i = 0; i < pending.size(); i++) {                // in seq order: ack the sender, relay to the rest
            Pending p = pending.get(i);
            if (seqs.get(i) == UpdateLog.MISMATCH) {               // cid reused with a different body
                p.sender().send(Reject.of(p.cid(), BAD_UPDATE));
                reload = true;
                continue;
            }
            p.sender().send(Ack.of(p.cid(), seqs.get(i)));
            relay(p, seqs.get(i));                                // skipped for a resend
        }
        pending.clear();
        if (reload) reload();                                     // our copy merged a body the log doesn't have
        if (abandoned) return;
        if (seq - snapshotSeq >= snapshotEvery) snapshot();
    }

    /** Sends a newly stored update to every participant except its sender. A resend (an old seq) isn't relayed again. */
    private void relay(Pending p, long s) {
        if (s <= seq) return;                                     // a resend, or a duplicate within the batch
        seq = s;
        Update frame = new Update(s, p.sender().user(), p.cid(), p.update().toJson());
        for (Participant q : participants) if (q != p.sender()) q.send(frame);
    }

    /** Replaces our copy with the stored state (snapshot + tail); everything pending was just stored. */
    private void reload() {
        try {
            doc = log.load(docId).orElseThrow().doc();
        } catch (RuntimeException e) {
            abandon();
        }
    }

    void leave(Participant p) {
        if (!participants.remove(p)) return;
        flush();
        if (participants.isEmpty() && !abandoned && seq > snapshotSeq) snapshot();   // most opens then replay nothing
    }

    private void snapshot() {
        try {
            log.saveSnapshot(docId, seq, doc);
            snapshotSeq = seq;
        } catch (RuntimeException e) {
            log_.warn("snapshot of {} at {} failed; the log still has every update", docId, seq, e);
        }
    }

    /** Drops the document: pending updates were never acked, and clients will resend them to the new owner. */
    void abandon() {
        abandoned = true;
        pending.clear();
        participants.forEach(p -> p.close("owner changed"));
        participants.clear();
        onAbandon.run();
        thread.shutdown();
    }
}
