package com.example.filesync;

import java.util.Arrays;
import java.util.List;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Reads a namespace's journal from a cursor: what devices apply, in order. */
@Repository
public class Journal {
    private final JdbcClient db;
    private final NamespaceHeads heads;

    Journal(JdbcClient db, NamespaceHeads heads) {
        this.db = db;
        this.heads = heads;
    }

    public record Entry(long seq, String fileId, String path, int rev, long size, List<String> blocks) {}

    public record Changes(List<Entry> entries, long cursor, boolean hasMore) {}

    public Changes since(long ns, long cursor, int limit) {
        List<Entry> rows = db.sql("""
                SELECT j.seq, j.file_id, j.path, j.rev, r.size, r.block_list
                FROM journal j JOIN revisions r USING (ns_id, file_id, rev)
                WHERE j.ns_id = ? AND j.seq > ? ORDER BY j.seq LIMIT ?""")
                .params(ns, cursor, limit + 1)
                .query((rs, i) -> new Entry(rs.getLong("seq"), rs.getString("file_id"), rs.getString("path"),
                        rs.getInt("rev"), rs.getLong("size"),
                        Arrays.asList((String[]) rs.getArray("block_list").getArray())))
                .list();
        boolean hasMore = rows.size() > limit;
        List<Entry> page = hasMore ? rows.subList(0, limit) : rows;
        return new Changes(page, page.isEmpty() ? cursor : page.getLast().seq(), hasMore);
    }

    /** After a restart, the in-memory heads start from the database, so a device that is behind is answered at once. */
    @EventListener(ApplicationReadyEvent.class)
    void loadHeads() {
        db.sql("SELECT ns_id, last_seq FROM namespaces")
                .query((rs, i) -> { heads.advance(rs.getLong(1), rs.getLong(2)); return null; }).list();
    }
}
