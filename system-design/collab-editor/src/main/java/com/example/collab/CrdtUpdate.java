package com.example.collab;

import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a client sends and the log stores: {"ops":[{"insert":"TLS ","id":[52,"priya-laptop"],"after":[16,"priya-laptop"]},
 * {"delete":[[3,"priya-laptop"]]}]}.
 */
public record CrdtUpdate(List<Op> ops) {

    public JsonNode toJson() {
        JsonNodeFactory f = JsonNodeFactory.instance;
        ObjectNode root = f.objectNode();
        ArrayNode ops = root.putArray("ops");
        for (Op op : this.ops) {
            ObjectNode o = ops.addObject();
            switch (op) {
                case Op.Insert i -> {
                    o.put("insert", i.text());
                    o.set("id", id(i.id()));
                    if (i.after() == null) o.putNull("after"); else o.set("after", id(i.after()));
                }
                case Op.Delete d -> {
                    ArrayNode ids = o.putArray("delete");
                    d.ids().forEach(id -> ids.add(id(id)));
                }
            }
        }
        return root;
    }

    /** Decodes the JSON shape only; CrdtDoc.validate checks what the update may do. */
    public static CrdtUpdate fromJson(JsonNode body) {
        JsonNode ops = body.path("ops");
        if (!ops.isArray() || ops.isEmpty()) throw new InvalidUpdateException("no ops");
        var result = new java.util.ArrayList<Op>();
        for (int k = 0; k < ops.size(); k++) {
            JsonNode o = ops.get(k);
            if (o.has("insert")) {
                String text = o.get("insert").asString();
                JsonNode after = o.path("after");
                result.add(new Op.Insert(id(o.path("id")), after.isNull() || after.isMissingNode() ? null : id(after), text));
            } else if (o.path("delete").isArray()) {
                var ids = new java.util.ArrayList<CharId>();
                for (int j = 0; j < o.get("delete").size(); j++) ids.add(id(o.get("delete").get(j)));
                result.add(new Op.Delete(List.copyOf(ids)));
            } else {
                throw new InvalidUpdateException("unknown op");
            }
        }
        return new CrdtUpdate(List.copyOf(result));
    }

    private static ArrayNode id(CharId id) {
        return JsonNodeFactory.instance.arrayNode().add(id.counter()).add(id.client());
    }

    private static CharId id(JsonNode n) {
        if (!n.isArray() || n.size() != 2 || !n.get(0).isIntegralNumber() || !n.get(1).isString())
            throw new InvalidUpdateException("bad character ID " + n);
        return new CharId(n.get(0).asLong(), n.get(1).asString());
    }
}
