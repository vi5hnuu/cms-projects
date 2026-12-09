package com.example.filesync.sync;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The desktop engine's planner. It never compares the local and remote trees with each other, only each one with
 * the synced tree (the last state both sides agreed on, like a merge base): that tells "deleted here" apart from
 * "created there". Each file is two fields, its path and its content (standing for the block list).
 */
public final class SyncPlanner {
    /** One file in a tree. */
    public record Node(String path, String content) {}

    public enum Step {
        NOTHING,              // both sides agree
        APPLY_SERVER_CHANGE,  // only the server changed: download / rename / delete here
        UPLOAD,               // only this device changed
        KEEP_SERVER_EDIT,     // deleted here, edited there: an edit beats a delete
        UPLOAD_AS_RESTORE,    // edited here, deleted there: an edit beats a delete
        CONFLICTED_COPY,      // content edited on both sides: keep both
        FOLLOW_SERVER_NAME,   // renamed differently on both sides: nothing is lost, take the server's name
        MERGE_AND_UPLOAD      // different fields changed: upload the merged result
    }

    /** What to do with one file, and the merged node where there is one. */
    public record Plan(Step step, Node result) {}

    private final Map<String, Node> synced, local, remote;

    public SyncPlanner(Map<String, Node> synced, Map<String, Node> local, Map<String, Node> remote) {
        this.synced = synced;
        this.local = local;
        this.remote = remote;
    }

    public Plan plan(String fileId) {
        Node s = synced.get(fileId), l = local.get(fileId), r = remote.get(fileId);
        if (Objects.equals(l, r)) return new Plan(Step.NOTHING, l);
        if (Objects.equals(l, s)) return new Plan(Step.APPLY_SERVER_CHANGE, r);
        if (Objects.equals(r, s)) return new Plan(Step.UPLOAD, l);
        if (l == null) return new Plan(Step.KEEP_SERVER_EDIT, r);
        if (r == null) return new Plan(Step.UPLOAD_AS_RESTORE, l);
        Merged<String> path = merge(s.path(), l.path(), r.path());
        Merged<String> content = merge(s.content(), l.content(), r.content());
        if (content.clash()) return new Plan(Step.CONFLICTED_COPY, l);
        if (path.clash()) return new Plan(Step.FOLLOW_SERVER_NAME, new Node(path.value(), content.value()));
        return new Plan(Step.MERGE_AND_UPLOAD, new Node(path.value(), content.value()));
    }

    private record Merged<T>(T value, boolean clash) {}

    /** Three-way merge of one field; on a clash the server's value wins and the caller decides what that means. */
    private static <T> Merged<T> merge(T base, T mine, T theirs) {
        if (Objects.equals(mine, theirs) || Objects.equals(theirs, base)) return new Merged<>(mine, false);
        if (Objects.equals(mine, base)) return new Merged<>(theirs, false);
        return new Merged<>(theirs, true);
    }

    /**
     * A file created here whose path clashes with a server path the way Windows and macOS compare names
     * (case and Unicode normalization) gets a new name before upload: "todo.md" -> "todo (1).md".
     */
    public Optional<String> clashFreeName(String newFileId) {
        String path = local.get(newFileId).path();
        boolean taken = remote.values().stream().anyMatch(n -> nameKey(n.path()).equals(nameKey(path)));
        if (!taken) return Optional.empty();
        int dot = path.lastIndexOf('.');
        return Optional.of(dot > path.lastIndexOf('/') ? path.substring(0, dot) + " (1)" + path.substring(dot)
                                                       : path + " (1)");
    }

    /** Names that only differ in case or in NFC/NFD form are the same name. */
    static String nameKey(String path) {
        return Normalizer.normalize(Normalizer.normalize(path, Normalizer.Form.NFD).toLowerCase(Locale.ROOT),
                Normalizer.Form.NFC);
    }

    /** The name a device gives its version when its commit loses a content conflict. */
    public static String conflictedCopyName(String path, String device) {
        int slash = path.lastIndexOf('/'), dot = path.lastIndexOf('.');
        String suffix = " (" + device + "'s conflicted copy)";
        return dot > slash ? path.substring(0, dot) + suffix + path.substring(dot) : path + suffix;
    }
}
