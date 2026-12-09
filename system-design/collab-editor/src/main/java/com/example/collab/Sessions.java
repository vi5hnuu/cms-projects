package com.example.collab;

import static com.example.collab.Frame.RejectCode.NO_ACCESS;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * This server's open documents. Opening one takes ownership (raises the epoch) and loads the newest
 * snapshot plus the log tail. Production puts a leased directory in front of many such servers
 * (article 352); the epoch, not the directory, is what keeps two owners from both appending.
 */
@Component
public class Sessions {
    private final Map<String, DocumentSession> open = new ConcurrentHashMap<>();
    private final UpdateLog log;
    private final Members members;
    private final long flushDelayMs;
    private final int snapshotEvery;

    public Sessions(UpdateLog log, Members members, @Value("${collab.flush-delay-ms}") long flushDelayMs,
                    @Value("${collab.snapshot-every}") int snapshotEvery) {
        this.log = log;
        this.members = members;
        this.flushDelayMs = flushDelayMs;
        this.snapshotEvery = snapshotEvery;
    }

    public void join(Participant p, long haveSeq) {
        DocumentSession s = open.computeIfAbsent(p.doc(), this::openSession);
        if (s == null) { p.send(Frame.Reject.of(null, NO_ACCESS)); return; }   // no such document
        p.attach(s);
        if (!s.execute(() -> s.join(p, haveSeq))) p.close("owner changed");
    }

    public void update(Participant p, ClientUpdate u) {
        DocumentSession s = p.session();
        if (s != null) s.execute(() -> s.onUpdate(p, u));
    }

    public void leave(Participant p) {
        DocumentSession s = p.session();
        if (s != null) s.execute(() -> s.leave(p));
    }

    private DocumentSession openSession(String docId) {
        Long epoch = log.claimOwnership(docId).orElse(null);   // first fence out any previous owner,
        if (epoch == null) return null;
        UpdateLog.Loaded loaded = log.load(docId).orElseThrow(); // then read: nothing older can append now
        DocumentSession[] self = new DocumentSession[1];
        self[0] = new DocumentSession(docId, epoch, loaded, log, members, flushDelayMs, snapshotEvery,
                () -> open.remove(docId, self[0]));
        return self[0];
    }
}
