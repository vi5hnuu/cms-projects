package com.example.collab;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * A plain-text sequence CRDT in the style of RGA. Every character has a unique {@link CharId} and is placed
 * after another character; deleted characters stay as tombstones. Concurrent inserts after the same character
 * are ordered by ID, larger first, so every copy that integrates the same updates holds the same text,
 * whatever order they arrived in (as long as a character arrives after the one it points at).
 *
 * The server and the clients run this same class: clients make updates with localInsert/localDelete,
 * the server checks them with validate, and everyone applies them with integrate.
 */
public final class CrdtDoc {
    /** Largest update the server accepts, in inserted plus deleted characters. */
    public static final int MAX_CHARS = 10_000;

    private static final class Item {
        final CharId id;
        final char ch;
        boolean deleted;

        Item(CharId id, char ch, boolean deleted) {
            this.id = id;
            this.ch = ch;
            this.deleted = deleted;
        }
    }

    private final List<Item> items = new ArrayList<>();     // document order, tombstones included
    private final Map<CharId, Item> byId = new HashMap<>();
    private long clock;                                       // largest counter seen (a Lamport clock)

    // ---------------------------------------------------------------- the server's check

    /**
     * Decodes a client's update and checks it against this copy: size, characters created only under the
     * client IDs this connection registered, every referenced character known, and a new character's counter
     * above the one it follows (the Lamport rule the merge relies on). Throws InvalidUpdateException.
     */
    public CrdtUpdate validate(JsonNode body, Set<String> clientIds) {
        CrdtUpdate update = CrdtUpdate.fromJson(body);
        Set<CharId> created = new HashSet<>();               // earlier ops of this same update
        int size = 0;
        for (Op op : update.ops()) {
            switch (op) {
                case Op.Insert i -> {
                    if (i.text().isEmpty() || i.id().counter() < 1) throw new InvalidUpdateException("empty insert");
                    if (!clientIds.contains(i.id().client()))
                        throw new InvalidUpdateException("client ID " + i.id().client() + " is not this connection's");
                    if (i.after() != null) {
                        if (!byId.containsKey(i.after()) && !created.contains(i.after()))
                            throw new InvalidUpdateException("unknown character " + i.after());
                        if (i.id().counter() <= i.after().counter())
                            throw new InvalidUpdateException("counter must be above the character it follows");
                    }
                    for (int k = 0; k < i.text().length(); k++) created.add(i.id().next(k));
                    size += i.text().length();
                }
                case Op.Delete d -> {
                    for (CharId id : d.ids())
                        if (!byId.containsKey(id) && !created.contains(id))
                            throw new InvalidUpdateException("unknown character " + id);
                    size += d.ids().size();
                }
            }
            if (size > MAX_CHARS) throw new InvalidUpdateException("too large");
        }
        return update;
    }

    // ---------------------------------------------------------------- the merge, run by every copy

    /** Applies an update. Applying it twice changes nothing: merging is idempotent. */
    public void integrate(CrdtUpdate update) {
        for (Op op : update.ops()) {
            switch (op) {
                case Op.Insert i -> {
                    CharId after = i.after();
                    for (int k = 0; k < i.text().length(); k++) {
                        CharId id = i.id().next(k);
                        integrateChar(id, after, i.text().charAt(k));
                        after = id;                           // the next character goes after this one
                    }
                }
                case Op.Delete d -> d.ids().forEach(id -> {
                    Item item = byId.get(id);
                    if (item != null) item.deleted = true;    // concurrent deletes of one character agree
                });
            }
        }
    }

    private void integrateChar(CharId id, CharId after, char ch) {
        if (byId.containsKey(id)) return;                     // already have it (a resend)
        if (after != null && !byId.containsKey(after)) return;  // points at nothing stored: dropped on every copy
        int i = after == null ? 0 : items.indexOf(byId.get(after)) + 1;
        // Concurrent inserts after the same character: larger IDs stay first, so skip past them (and past
        // everything typed after them, which always has even larger counters).
        while (i < items.size() && items.get(i).id.compareTo(id) > 0) i++;
        Item item = new Item(id, ch, false);
        items.add(i, item);
        byId.put(id, item);
        clock = Math.max(clock, id.counter());
    }

    // ---------------------------------------------------------------- local edits, as a client makes them

    /** Types text at a visible index; returns the update to send. */
    public CrdtUpdate localInsert(int index, String text, String clientId) {
        CharId after = index == 0 ? null : visible().get(index - 1).id;
        CrdtUpdate update = new CrdtUpdate(List.of(new Op.Insert(new CharId(clock + 1, clientId), after, text)));
        integrate(update);
        return update;
    }

    /** Deletes count visible characters starting at index; returns the update to send. */
    public CrdtUpdate localDelete(int index, int count) {
        List<CharId> ids = visible().subList(index, index + count).stream().map(it -> it.id).toList();
        CrdtUpdate update = new CrdtUpdate(List.of(new Op.Delete(ids)));
        integrate(update);
        return update;
    }

    public String text() {
        StringBuilder sb = new StringBuilder();
        for (Item it : items) if (!it.deleted) sb.append(it.ch);
        return sb.toString();
    }

    private List<Item> visible() {
        return items.stream().filter(it -> !it.deleted).toList();
    }

    // ---------------------------------------------------------------- snapshots

    /** The whole state, tombstones included: {"chars":[[1,"priya-laptop","R",false],...]}. */
    public JsonNode encode() {
        ObjectNode root = JsonNodeFactory.instance.objectNode();
        ArrayNode chars = root.putArray("chars");
        for (Item it : items)
            chars.addArray().add(it.id.counter()).add(it.id.client()).add(String.valueOf(it.ch)).add(it.deleted);
        return root;
    }

    public static CrdtDoc decode(JsonNode state) {
        CrdtDoc doc = new CrdtDoc();
        JsonNode chars = state.path("chars");
        for (int k = 0; k < chars.size(); k++) {
            JsonNode c = chars.get(k);
            Item item = new Item(new CharId(c.get(0).asLong(), c.get(1).asString()), c.get(2).asString().charAt(0),
                    c.get(3).asBoolean());
            doc.items.add(item);
            doc.byId.put(item.id, item);
            doc.clock = Math.max(doc.clock, item.id.counter());
        }
        return doc;
    }
}
