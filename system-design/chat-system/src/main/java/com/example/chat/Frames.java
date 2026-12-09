package com.example.chat;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The server's socket frames (article 298): small JSON envelopes with a type. */
final class Frames {
    private Frames() {
    }

    static ObjectNode message(JsonMapper json, MessageStored e) {
        ObjectNode f = json.createObjectNode().put("type", "message").put("conv", e.conversationId())
                .put("seq", e.seq()).put("sender", e.senderId()).put("kind", e.kind()).put("body", e.body());
        if (e.refSeq() != null) f.put("ref_seq", e.refSeq());
        return f;
    }

    static ObjectNode accepted(JsonMapper json, Accepted a) {
        return json.createObjectNode().put("type", "accepted").put("client_msg_id", a.clientMsgId())
                .put("conv", a.conversationId()).put("seq", a.seq());
    }

    static ObjectNode rejected(JsonMapper json, String clientMsgId, String code) {
        return json.createObjectNode().put("type", "rejected").put("client_msg_id", clientMsgId).put("code", code);
    }

    static ObjectNode changes(JsonMapper json, Changes c) {
        ObjectNode f = json.createObjectNode().put("type", "changes");
        var items = f.putArray("items");
        c.items().forEach(i -> items.addObject().put("conv", i.conv()).put("last_seq", i.lastSeq()));
        return f.put("version", c.version());
    }

    static ObjectNode pong(JsonMapper json) {
        return json.createObjectNode().put("type", "pong");
    }
}
