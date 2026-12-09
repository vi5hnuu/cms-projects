package com.example.chat;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator.OverflowStrategy;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The gateway: one WebSocket per device. Handles hello (register, then sync), send and ping, and hands
 * messages published on this gateway's Redis channel to the right connection. delivered, read and typing
 * frames are accepted and ignored: the project leaves receipts and typing to the articles.
 */
@Component
public class ChatSocketHandler extends TextWebSocketHandler {
    private static final Set<String> KINDS = Set.of("text", "edit", "delete");

    private final Map<String, Connection> connections = new ConcurrentHashMap<>();   // by device ID
    private final AtomicLong epochs = new AtomicLong(System.currentTimeMillis());     // never reused after a restart
    private final Devices devices;
    private final DeviceRegistry registry;
    private final SyncService sync;
    private final SendService sendService;
    private final JsonMapper json;
    private final String gatewayId;

    ChatSocketHandler(Devices devices, DeviceRegistry registry, SyncService sync, SendService sendService,
                      JsonMapper json, @Value("${chat.gateway-id}") String gatewayId) {
        this.devices = devices;
        this.registry = registry;
        this.sync = sync;
        this.sendService = sendService;
        this.json = json;
        this.gatewayId = gatewayId;
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        JsonNode f = json.readTree(message.getPayload());
        String type = f.path("type").asString();
        Connection conn = (Connection) session.getAttributes().get("conn");
        if (type.equals("hello")) hello(session, f);
        else if (conn == null) session.close(CloseStatus.POLICY_VIOLATION.withReason("hello first"));
        else if (type.equals("send")) send(conn, f);
        else if (type.equals("ping")) conn.send(write(Frames.pong(json)));   // answered here, never reaches the backend
    }

    private void hello(WebSocketSession session, JsonNode f) throws Exception {
        String deviceId = f.path("device").asString();
        String userId = devices.userOf(deviceId).orElse(null);
        if (userId == null) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("unknown device"));
            return;
        }
        var bounded = new ConcurrentWebSocketSessionDecorator(session, 5_000, 64 * 1024, OverflowStrategy.TERMINATE);
        Connection conn = new Connection(bounded, userId, new DeviceRoute(deviceId, gatewayId, epochs.incrementAndGet()));
        session.getAttributes().put("conn", conn);
        connections.put(deviceId, conn);
        registry.register(userId, conn.route());                               // 1. register: new messages come here
        Changes changes = sync.changesSince(userId, f.path("synced_version").asLong(0));   // 2. then sync
        conn.finishSync(write(Frames.changes(json, changes)));                 // 3. answer, then release held messages
    }

    private void send(Connection conn, JsonNode f) {
        String clientMsgId = f.path("client_msg_id").asString();
        String kind = f.path("kind").asString("text");
        if (clientMsgId.isEmpty() || !KINDS.contains(kind)) {
            conn.send(write(Frames.rejected(json, clientMsgId, "bad_request")));
            return;
        }
        Long refSeq = f.hasNonNull("ref_seq") ? f.get("ref_seq").asLong() : null;
        var c = new SendCommand(f.path("conv").asString(), conn.userId(), conn.route().deviceId(),
                clientMsgId, kind, refSeq, f.path("body").asString(""));
        try {
            conn.send(write(Frames.accepted(json, sendService.send(c))));    // after the commit
        } catch (NotAMemberException e) {
            conn.send(write(Frames.rejected(json, clientMsgId, "not_a_member")));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        if (session.getAttributes().get("conn") instanceof Connection conn) {
            connections.remove(conn.route().deviceId(), conn);
            registry.unregister(conn.userId(), conn.route());                 // conditional: keeps a newer registration
        }
    }

    /** A message published on this gateway's channel by a fan-out worker. */
    void deliver(String envelope) {
        JsonNode e = json.readTree(envelope);
        Connection conn = connections.get(e.path("device").asString());
        if (conn != null && conn.route().epoch() == e.path("epoch").asLong()) conn.deliver(write(e.get("frame")));
    }

    private String write(JsonNode frame) {
        return json.writeValueAsString(frame);
    }
}
