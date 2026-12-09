package com.example.collab;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An editor over a real WebSocket (JDK client). It keeps a local CRDT copy: its own edits apply at once,
 * other people's arrive as update frames. It remembers which of its updates are still unacknowledged.
 */
final class TestClient implements WebSocket.Listener {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    final String doc, user, clientId;
    final Set<String> unacked = ConcurrentHashMap.newKeySet();
    private CrdtDoc copy = new CrdtDoc();
    private final StringBuilder partial = new StringBuilder();
    private volatile boolean joined;
    private WebSocket ws;
    private int next;

    private TestClient(String doc, String user, String clientId) {
        this.doc = doc;
        this.user = user;
        this.clientId = clientId;
    }

    static TestClient join(int port, String doc, String user, String clientId) {
        TestClient c = new TestClient(doc, user, clientId);
        c.ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/v1/socket"), c).join();
        c.sendFrame(JSON.createObjectNode().put("type", "join").put("doc", doc).put("user", user)
                .put("client_id", clientId).put("have_seq", 0).toString());
        return c;
    }

    boolean joined() { return joined; }

    synchronized String text() { return copy.text(); }

    /** One random local edit, sent at once without waiting for anything. */
    void randomEdit(java.util.Random rnd) {
        String cid;
        CrdtUpdate u;
        synchronized (this) {
            String text = copy.text();
            cid = user + "-" + (++next);
            if (!text.isEmpty() && rnd.nextInt(4) == 0) u = copy.localDelete(rnd.nextInt(text.length()), 1);
            else u = copy.localInsert(rnd.nextInt(text.length() + 1), user.substring(0, 1), clientId);
            unacked.add(cid);
        }
        sendFrame(JSON.createObjectNode().put("type", "update").put("doc", doc).put("cid", cid)
                .set("body", u.toJson()).toString());
    }

    private void sendFrame(String frame) {
        synchronized (ws) {
            ws.sendText(frame, true).join();
        }
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            JsonNode f = JSON.readTree(partial.toString());
            partial.setLength(0);
            synchronized (this) {
                switch (f.path("type").asString()) {
                    case "joined" -> { copy = CrdtDoc.decode(f.get("state")); joined = true; }
                    case "update" -> copy.integrate(CrdtUpdate.fromJson(f.get("body")));
                    case "ack" -> unacked.remove(f.path("cid").asString());
                    default -> throw new AssertionError("unexpected " + f);
                }
            }
        }
        webSocket.request(1);
        return null;
    }

    void close() {
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "").join();
    }
}
