package com.example.kvstore.storage;

import com.example.kvstore.model.StoredRecord;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Writes this node holds for a home replica that was down (hinted handoff). Kept apart from the node's own
 * data, in its own log, keyed by "target|key"; several hints for one key merge into one.
 */
public final class HintStore implements AutoCloseable {

    private static final char SEP = '|';
    private final LogStore log;

    public HintStore(LogStore log) {
        this.log = log;
    }

    public synchronized void add(String target, String key, StoredRecord record) {
        String id = target + SEP + key;
        log.put(id, StoredRecord.merge(log.get(id), record));
    }

    /** Hints waiting for one target, key to record. */
    public synchronized Map<String, StoredRecord> pendingFor(String target) {
        Map<String, StoredRecord> out = new LinkedHashMap<>();
        String prefix = target + SEP;
        for (String id : log.keys()) {
            if (id.startsWith(prefix)) {
                out.put(id.substring(prefix.length()), log.get(id));
            }
        }
        return out;
    }

    /** Deletes a delivered hint, unless a newer hint for the same key merged in while it was being sent. */
    public synchronized boolean removeIfUnchanged(String target, String key, StoredRecord delivered) {
        String id = target + SEP + key;
        if (Objects.equals(log.get(id), delivered)) {
            log.remove(id);
            return true;
        }
        return false;
    }

    /** Hint count per target node. */
    public synchronized Map<String, Integer> counts() {
        Map<String, Integer> counts = new TreeMap<>();
        for (String id : log.keys()) {
            counts.merge(id.substring(0, id.indexOf(SEP)), 1, Integer::sum);
        }
        return counts;
    }

    public synchronized void compact() {
        log.compact((id, rec) -> rec);
    }

    public void sync() {
        log.sync();
    }

    @Override
    public void close() {
        log.close();
    }
}
