package com.example.crawler.crawl;

import static com.example.crawler.crawl.HostRepository.instant;
import static com.example.crawler.crawl.HostRepository.ts;

import com.example.crawler.frontier.UrlRecord;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The urls table: every known URL, when it is due, and what the last fetch found. The frontier's disk. */
public class UrlRepository {
    private final JdbcClient db;

    public UrlRepository(JdbcClient db) {
        this.db = db;
    }

    /** A URL row as stored. */
    public record UrlRow(long fp, String url, String host, String kind, int depth, double priority, Instant nextFetchAt,
                         boolean inFrontier, Duration revisit, String state, Integer lastStatus, Instant lastFetchedAt,
                         byte[] contentSha256, int fetches, int changes) {}

    public boolean insertNew(UrlRecord u, Instant due, Duration revisit) {
        return db.sql("""
                INSERT INTO urls (url_fp, url, host, kind, depth, priority, next_fetch_at, revisit_s)
                VALUES (:fp, :url, :host, :kind, :depth, :priority, :due, :revisit)
                ON CONFLICT (url_fp) DO NOTHING
                """)
            .param("fp", u.fp()).param("url", u.url()).param("host", u.host()).param("kind", u.kind().name())
            .param("depth", u.depth()).param("priority", u.priority()).param("due", ts(due))
            .param("revisit", revisit.toSeconds())
            .update() == 1;
    }

    /**
     * Moves due URLs into memory, best first, and marks them so the next call doesn't take them again
     * (article 289's lease, for a single node: "this node holds it in its frontier").
     */
    public List<UrlRecord> takeDue(Instant now, int limit) {
        return db.sql("""
                UPDATE urls SET in_frontier = true
                WHERE url_fp IN (
                  SELECT u.url_fp FROM urls u JOIN hosts h ON h.host = u.host
                  WHERE NOT u.in_frontier AND u.next_fetch_at <= :now AND NOT h.blocked
                  ORDER BY u.priority DESC, u.next_fetch_at, u.discovered
                  LIMIT :limit
                  FOR UPDATE OF u SKIP LOCKED)
                RETURNING url_fp, url, kind, depth, priority, etag, last_modified
                """)
            .param("now", ts(now)).param("limit", limit)
            .query((rs, i) -> new UrlRecord(rs.getLong("url_fp"), URI.create(rs.getString("url")),
                UrlRecord.Kind.valueOf(rs.getString("kind")), rs.getInt("depth"), rs.getDouble("priority"),
                rs.getString("etag"), rs.getString("last_modified"), 0))
            .list();
    }

    /** The earliest due time among URLs still on disk. */
    public Optional<Instant> nextDue() {
        return db.sql("SELECT min(u.next_fetch_at) FROM urls u JOIN hosts h ON h.host = u.host WHERE NOT u.in_frontier AND NOT h.blocked")
            .query((rs, i) -> instant(rs.getTimestamp(1))).optional();
    }

    /** At startup nothing is in this node's memory any more: every URL is back on disk. */
    public int releaseAll() {
        return db.sql("UPDATE urls SET in_frontier = false WHERE in_frontier").update();
    }

    public List<Long> fingerprints() {
        return db.sql("SELECT url_fp FROM urls").query(Long.class).list();
    }

    public Optional<UrlRow> find(long fp) {
        return db.sql("SELECT * FROM urls WHERE url_fp = :fp").param("fp", fp)
            .query((rs, i) -> new UrlRow(rs.getLong("url_fp"), rs.getString("url"), rs.getString("host"),
                rs.getString("kind"), rs.getInt("depth"), rs.getDouble("priority"), instant(rs.getTimestamp("next_fetch_at")),
                rs.getBoolean("in_frontier"), Duration.ofSeconds(rs.getLong("revisit_s")), rs.getString("state"),
                (Integer) rs.getObject("last_status"), instant(rs.getTimestamp("last_fetched_at")),
                rs.getBytes("content_sha256"), rs.getInt("fetches"), rs.getInt("changes")))
            .optional();
    }

    /** After a fetch: what it found, and when to come back. */
    public void fetched(long fp, String state, int status, Instant at, String etag, String lastModified,
                        byte[] sha256, boolean changed, Duration revisit, Instant next) {
        db.sql("""
                UPDATE urls SET state = :state, last_status = :status, last_fetched_at = :at,
                  etag = coalesce(:etag, etag), last_modified = coalesce(:lm, last_modified),
                  content_sha256 = coalesce(:sha, content_sha256), fetches = fetches + 1,
                  changes = changes + :changed, revisit_s = :revisit, next_fetch_at = :next, in_frontier = false,
                  priority = least(priority, 1.0)          -- a refetch hint is used up by the fetch
                WHERE url_fp = :fp
                """)
            .param("state", state).param("status", status).param("at", ts(at)).param("etag", etag)
            .param("lm", lastModified).param("sha", sha256).param("changed", changed ? 1 : 0)
            .param("revisit", revisit.toSeconds()).param("next", ts(next)).param("fp", fp)
            .update();
    }

    /** No fetch happened (or it failed for good): park the URL until {@code next}. */
    public void reschedule(long fp, String state, Instant next) {
        db.sql("UPDATE urls SET state = :state, next_fetch_at = :next, in_frontier = false WHERE url_fp = :fp")
            .param("state", state).param("next", ts(next)).param("fp", fp).update();
    }

    /** A hint (refetch API, sitemap lastmod): due now, at least this priority. In-memory URLs are raised by the frontier. */
    public void hint(long fp, double priority, Instant due) {
        db.sql("""
                UPDATE urls SET priority = greatest(priority, :p),
                  next_fetch_at = CASE WHEN in_frontier THEN next_fetch_at ELSE least(next_fetch_at, :due) END
                WHERE url_fp = :fp
                """)
            .param("p", priority).param("due", ts(due)).param("fp", fp).update();
    }

    public int countByHost(String host) {
        return db.sql("SELECT count(*) FROM urls WHERE host = :h").param("h", host).query(Integer.class).single();
    }
}
