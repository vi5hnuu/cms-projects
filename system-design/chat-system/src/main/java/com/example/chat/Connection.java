package com.example.chat;

import java.util.ArrayList;
import java.util.List;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/** What a gateway holds for one device: the socket, who is on it, and messages held back during its sync. */
final class Connection {
    private final WebSocketSession session;   // bounded send buffer: overflow closes it (the device resyncs)
    private final String userId;
    private final DeviceRoute route;
    private List<String> held = new ArrayList<>();   // non-null until the sync answer has gone out

    Connection(WebSocketSession session, String userId, DeviceRoute route) {
        this.session = session;
        this.userId = userId;
        this.route = route;
    }

    String userId() {
        return userId;
    }

    DeviceRoute route() {
        return route;
    }

    /** A live message: held while the sync is running, sent at once afterwards. */
    synchronized void deliver(String frame) {
        if (held != null) held.add(frame);
        else send(frame);
    }

    /** Sends the sync answer, then everything that arrived meanwhile; the device merges by seq. */
    synchronized void finishSync(String changesFrame) {
        send(changesFrame);
        held.forEach(this::send);
        held = null;
    }

    void send(String frame) {
        try {
            session.sendMessage(new TextMessage(frame));
        } catch (Exception e) {                // closed, or the bounded buffer overflowed
            try {
                session.close(CloseStatus.SESSION_NOT_RELIABLE);
            } catch (Exception ignored) {
                // already closed
            }
        }
    }
}
