package com.example.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A device app in a test: a JDK WebSocket client that records every frame the gateway sends. */
final class TestDevice implements WebSocket.Listener, AutoCloseable {
    private final BlockingQueue<JsonNode> frames = new LinkedBlockingQueue<>();
    private final JsonMapper json;
    private final StringBuilder partial = new StringBuilder();
    private WebSocket ws;

    private TestDevice(JsonMapper json) {
        this.json = json;
    }

    static TestDevice connect(int port, JsonMapper json, String device, long syncedVersion) {
        TestDevice d = new TestDevice(json);
        d.ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/v1/socket"), d).join();
        d.sendFrame("{\"type\":\"hello\",\"device\":\"" + device + "\",\"synced_version\":" + syncedVersion + "}");
        return d;
    }

    void send(String conv, String clientMsgId, String body) {
        sendFrame(json.writeValueAsString(json.createObjectNode().put("type", "send").put("conv", conv)
                .put("client_msg_id", clientMsgId).put("kind", "text").put("body", body)));
    }

    void sendFrame(String frame) {
        ws.sendText(frame, true).join();
    }

    /** The next frame, which must have this type. */
    JsonNode next(String type) throws InterruptedException {
        JsonNode f = frames.poll(10, TimeUnit.SECONDS);
        assertThat(f).as("a '" + type + "' frame within 10 s").isNotNull();
        assertThat(f.path("type").asString()).as(f.toString()).isEqualTo(type);
        return f;
    }

    /** Everything received so far that hasn't been read with next(). */
    List<JsonNode> drain() {
        List<JsonNode> rest = new ArrayList<>();
        frames.drainTo(rest);
        return rest;
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            frames.add(json.readTree(partial.toString()));
            partial.setLength(0);
        }
        webSocket.request(1);
        return null;
    }

    @Override
    public void close() {
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "").join();
    }
}
