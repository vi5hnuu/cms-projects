package com.example.collab;

import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** Frames the server sends, as in article 352: joined, ack, update, reject. */
public sealed interface Frame {
    ObjectNode toJson(String doc);

    private static ObjectNode frame(String type, String doc) {
        return JsonNodeFactory.instance.objectNode().put("type", type).put("doc", doc);
    }

    enum RejectCode {
        READ_ONLY, BAD_UPDATE, NO_ACCESS, CLIENT_ID_TAKEN;

        String code() { return name().toLowerCase(Locale.ROOT); }
    }

    /** The update is stored at seq (for a resend: where it was stored the first time). */
    record Ack(String cid, long seq) implements Frame {
        public static Ack of(String cid, long seq) { return new Ack(cid, seq); }

        public ObjectNode toJson(String doc) { return frame("ack", doc).put("cid", cid).put("seq", seq); }
    }

    /** Not stored and not relayed. A join reject has no cid. */
    record Reject(String cid, RejectCode code) implements Frame {
        public static Reject of(String cid, RejectCode code) { return new Reject(cid, code); }

        public ObjectNode toJson(String doc) { return frame("reject", doc).put("cid", cid).put("code", code.code()); }
    }

    /** Someone's stored update, relayed to everyone else (and replayed on a join with have_seq). */
    record Update(long seq, String author, String cid, JsonNode body) implements Frame {
        public ObjectNode toJson(String doc) {
            ObjectNode f = frame("update", doc).put("seq", seq).put("author", author).put("cid", cid);
            f.set("body", body);
            return f;
        }
    }

    /** Joined at seq: the whole state for a new client (have_seq 0), otherwise the updates after have_seq. */
    record Joined(Role role, long seq, JsonNode state, List<Update> updates) implements Frame {
        public ObjectNode toJson(String doc) {
            ObjectNode f = frame("joined", doc).put("role", role.name().toLowerCase(Locale.ROOT)).put("seq", seq);
            if (state != null) f.set("state", state);
            else {
                var list = f.putArray("updates");
                updates.forEach(u -> list.add(u.toJson(doc)));
            }
            return f;
        }
    }
}
