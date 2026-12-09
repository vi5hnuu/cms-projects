package com.example.collab;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The collaboration socket at /v1/socket. One socket can join several documents; each frame names its doc.
 * Client frames: {"type":"join","doc","user","client_id","have_seq"} and {"type":"update","doc","cid","body"}.
 */
@Component
public class CollabSocketHandler extends TextWebSocketHandler {
    /** Closing with this code tells the client: rejoin with have_seq and resend your outbox. */
    static final int OWNER_CHANGED = 4001;

    private final Sessions sessions;
    private final JsonMapper json;

    CollabSocketHandler(Sessions sessions, JsonMapper json) {
        this.sessions = sessions;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        // Several document threads may write to one socket: the decorator serialises the writes.
        session.getAttributes().put("out", new ConcurrentWebSocketSessionDecorator(session, 5_000, 1 << 20));
        session.getAttributes().put("docs", new ConcurrentHashMap<String, Participant>());
    }

    @Override
    @SuppressWarnings("unchecked")
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        JsonNode f = json.readTree(message.getPayload());
        var docs = (Map<String, Participant>) session.getAttributes().get("docs");
        String doc = f.path("doc").asString();
        switch (f.path("type").asString()) {
            case "join" -> {
                var p = new Participant(doc, f.path("user").asString(), f.path("client_id").asString(),
                        transport((WebSocketSession) session.getAttributes().get("out")));
                if (docs.putIfAbsent(doc, p) == null) sessions.join(p, f.path("have_seq").asLong(0));
            }
            case "update" -> {
                Participant p = docs.get(doc);
                if (p != null) sessions.update(p, new ClientUpdate(f.path("cid").asString(), f.path("body")));
            }
            default -> { }
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        ((Map<String, Participant>) session.getAttributes().get("docs")).values().forEach(sessions::leave);
    }

    private Transport transport(WebSocketSession out) {
        return new Transport() {
            public void deliver(ObjectNode frame) {
                try {
                    out.sendMessage(new TextMessage(json.writeValueAsString(frame)));
                } catch (IOException | IllegalStateException e) {
                    // the socket is gone; the client resyncs with have_seq when it reconnects
                }
            }

            public void close(String reason) {
                try {
                    out.close(new CloseStatus(OWNER_CHANGED, reason));
                } catch (IOException e) {
                    // already closed
                }
            }
        };
    }
}
