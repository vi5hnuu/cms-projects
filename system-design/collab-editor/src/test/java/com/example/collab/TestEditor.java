package com.example.collab;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * An editor connected to a session server in the same process (no socket): it records every frame and keeps
 * its own CRDT copy, applying joined and update frames as the test reads them.
 */
final class TestEditor implements Transport {
    final String user;
    final String clientId;
    CrdtDoc copy = new CrdtDoc();
    final Participant participant;
    private final Sessions server;
    private final BlockingQueue<ObjectNode> frames = new LinkedBlockingQueue<>();
    volatile String closedReason;

    private TestEditor(Sessions server, String doc, String user, String clientId) {
        this.server = server;
        this.user = user;
        this.clientId = clientId;
        this.participant = new Participant(doc, user, clientId, this);
    }

    static TestEditor join(Sessions server, String doc, String user, String clientId, long haveSeq) {
        TestEditor e = new TestEditor(server, doc, user, clientId);
        server.join(e.participant, haveSeq);
        return e;
    }

    /** Types text at a visible index of the local copy and sends it with this client update ID. */
    CrdtUpdate type(String cid, int index, String text) {
        CrdtUpdate u = copy.localInsert(index, text, clientId);
        send(cid, u);
        return u;
    }

    /** The same client reconnecting (to this or another server), keeping its local copy. */
    TestEditor rejoin(Sessions to, long haveSeq) {
        TestEditor e = new TestEditor(to, participant.doc(), user, clientId);
        e.copy = copy;
        to.join(e.participant, haveSeq);
        return e;
    }

    void send(String cid, CrdtUpdate u) {
        server.update(participant, new ClientUpdate(cid, u.toJson()));
    }

    void leave() {
        server.leave(participant);
    }

    /** The next frame, which must have this type. */
    ObjectNode next(String type) throws InterruptedException {
        ObjectNode f = frames.poll(10, TimeUnit.SECONDS);
        assertThat(f).as("a '" + type + "' frame within 10 s for " + user).isNotNull();
        assertThat(f.path("type").asString()).as(f.toString()).isEqualTo(type);
        if (type.equals("update")) copy.integrate(CrdtUpdate.fromJson(f.get("body")));
        if (type.equals("joined")) {
            if (f.has("state")) copy = CrdtDoc.decode(f.get("state"));
            else for (JsonNode u : list(f.get("updates"))) copy.integrate(CrdtUpdate.fromJson(u.get("body")));
        }
        return f;
    }

    List<ObjectNode> drain() {
        List<ObjectNode> rest = new ArrayList<>();
        frames.drainTo(rest);
        return rest;
    }

    @Override
    public void deliver(ObjectNode frame) {
        frames.add(frame);
    }

    @Override
    public void close(String reason) {
        closedReason = reason;
    }

    private static List<JsonNode> list(JsonNode array) {
        List<JsonNode> l = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) l.add(array.get(i));
        return l;
    }
}
