package com.example.crawler.crawl;

import static com.example.crawler.crawl.HostRepository.ts;

import com.example.crawler.store.WarcWriter.WarcRef;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The pages.fetched log of article 289: one event per fetch, appended in order and read by offset at the
 * consumer's own pace. A table with an increasing id stands in for the log topic.
 */
public class PagesFetched {
    public record Warc(String file, long offset, long length) {}

    public record Event(long id, String url, Instant fetchedAt, int status, String contentSha256, Boolean changed,
                        String duplicateOf, String nearDuplicateOf, Integer nearDistance, boolean noindex,
                        boolean truncated, Warc warc, Integer outlinks) {}

    private final JdbcClient db;

    public PagesFetched(JdbcClient db) {
        this.db = db;
    }

    public void append(String url, Instant at, int status, byte[] sha256, Boolean changed, String duplicateOf,
                       String nearDuplicateOf, Integer nearDistance, boolean noindex, boolean truncated, WarcRef warc, Integer outlinks) {
        db.sql("""
                INSERT INTO pages_fetched (url, fetched_at, status, content_sha256, changed, duplicate_of,
                  near_duplicate_of, near_distance, noindex, truncated, warc_file, warc_offset, warc_length, outlinks)
                VALUES (:url, :at, :status, :sha, :changed, :dup, :near, :dist, :noindex, :truncated, :file, :offset, :length, :outlinks)
                """)
            .param("url", url).param("at", ts(at)).param("status", status).param("sha", sha256)
            .param("changed", changed).param("dup", duplicateOf).param("near", nearDuplicateOf)
            .param("dist", nearDistance).param("noindex", noindex).param("truncated", truncated)
            .param("file", warc == null ? null : warc.file())
            .param("offset", warc == null ? null : warc.offset())
            .param("length", warc == null ? null : warc.length())
            .param("outlinks", outlinks)
            .update();
    }

    /** An event that carries only the status: a 304, a redirect, an error, a page we don't parse. */
    public void visit(String url, Instant at, int status) {
        append(url, at, status, null, null, null, null, null, false, false, null, null);
    }

    public List<Event> after(long id, int limit) {
        return db.sql("SELECT * FROM pages_fetched WHERE id > :id ORDER BY id LIMIT :limit")
            .param("id", id).param("limit", limit)
            .query((rs, i) -> {
                byte[] sha = rs.getBytes("content_sha256");
                String file = rs.getString("warc_file");
                return new Event(rs.getLong("id"), rs.getString("url"), rs.getTimestamp("fetched_at").toInstant(),
                    rs.getInt("status"), sha == null ? null : HexFormat.of().formatHex(sha),
                    (Boolean) rs.getObject("changed"), rs.getString("duplicate_of"), rs.getString("near_duplicate_of"),
                    (Integer) rs.getObject("near_distance"), rs.getBoolean("noindex"), rs.getBoolean("truncated"),
                    file == null ? null : new Warc(file, rs.getLong("warc_offset"), rs.getLong("warc_length")),
                    (Integer) rs.getObject("outlinks"));
            })
            .list();
    }
}
