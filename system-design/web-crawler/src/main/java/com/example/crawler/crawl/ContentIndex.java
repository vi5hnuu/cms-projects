package com.example.crawler.crawl;

import com.example.crawler.content.SimHash;
import com.example.crawler.store.WarcWriter.WarcRef;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Article 290's content index, the one global structure (sharded by hash in production): exact duplicates by
 * SHA-256 of the body, near-duplicates by SimHash looked up through the four 16-bit blocks.
 */
public class ContentIndex {
    public record Stored(String url, long simhash, WarcRef warc) {}

    public record Near(String url, int distance) {}

    private final JdbcClient db;

    public ContentIndex(JdbcClient db) {
        this.db = db;
    }

    public Optional<Stored> exact(byte[] sha256) {
        return db.sql("SELECT url, simhash, warc_file, warc_offset, warc_length FROM contents WHERE sha256 = :sha")
            .param("sha", sha256)
            .query((rs, i) -> new Stored(rs.getString("url"), rs.getLong("simhash"),
                new WarcRef(rs.getString("warc_file"), rs.getLong("warc_offset"), rs.getLong("warc_length"))))
            .optional();
    }

    /** The closest stored fingerprint within {@code maxBits}, among those sharing at least one 16-bit block. */
    public Optional<Near> nearest(long simhash, int maxBits) {
        return db.sql("SELECT url, simhash FROM contents WHERE b0 = :b0 OR b1 = :b1 OR b2 = :b2 OR b3 = :b3")
            .param("b0", SimHash.block(simhash, 0)).param("b1", SimHash.block(simhash, 1))
            .param("b2", SimHash.block(simhash, 2)).param("b3", SimHash.block(simhash, 3))
            .query((rs, i) -> new Near(rs.getString("url"), SimHash.distance(simhash, rs.getLong("simhash"))))
            .list().stream()
            .filter(n -> n.distance() <= maxBits)
            .min(java.util.Comparator.comparingInt(Near::distance));
    }

    public void insert(byte[] sha256, long simhash, String url, WarcRef warc) {
        db.sql("""
                INSERT INTO contents (sha256, simhash, url, b0, b1, b2, b3, warc_file, warc_offset, warc_length)
                VALUES (:sha, :sim, :url, :b0, :b1, :b2, :b3, :file, :offset, :length)
                ON CONFLICT (sha256) DO NOTHING
                """)
            .param("sha", sha256).param("sim", simhash).param("url", url)
            .param("b0", SimHash.block(simhash, 0)).param("b1", SimHash.block(simhash, 1))
            .param("b2", SimHash.block(simhash, 2)).param("b3", SimHash.block(simhash, 3))
            .param("file", warc.file()).param("offset", warc.offset()).param("length", warc.length())
            .update();
    }
}
