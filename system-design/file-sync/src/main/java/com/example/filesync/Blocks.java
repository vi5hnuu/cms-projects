package com.example.filesync;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Content-addressed block storage: a block's name is the SHA-256 of its bytes, kept once per namespace. */
@Repository
public class Blocks {
    private final JdbcClient db;

    Blocks(JdbcClient db) {
        this.db = db;
    }

    /** The hashes this namespace doesn't store yet. The stored ones are touched, so the collector leaves them alone. */
    public List<String> missing(long ns, List<String> hashes, Instant now) {
        Set<String> stored = touch(ns, hashes, now);
        return hashes.stream().distinct().filter(h -> !stored.contains(h)).toList();
    }

    /**
     * Sets last_seen on every listed block that exists and returns the ones it found. A commit calls this inside
     * its own transaction: the row locks it takes are what make a racing collector wait and re-check.
     */
    public Set<String> touch(long ns, Collection<String> hashes, Instant now) {
        return new HashSet<>(db.sql("UPDATE blocks SET last_seen = ? WHERE ns_id = ? AND hash = ANY (?) RETURNING hash")
                .params(at(now), ns, hashes.toArray(String[]::new))
                .query(String.class).list());
    }

    /** Stores a block if its bytes hash to its name. Returns true if it was new, false if it was already stored. */
    public boolean put(long ns, String hash, byte[] data, Instant now) {
        if (!sha256(data).equals(hash)) throw new BadBlockException(hash, sha256(data));
        return db.sql("""
                INSERT INTO blocks (ns_id, hash, size, data, last_seen) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (ns_id, hash) DO UPDATE SET last_seen = EXCLUDED.last_seen
                RETURNING (xmax = 0)""")                                 // xmax = 0: the row was inserted, not updated
                .params(ns, hash, data.length, data, at(now))
                .query(Boolean.class).single();
    }

    /** Total size of a block list (a block listed twice counts twice: that's the file's size). */
    long sizeOf(long ns, List<String> hashes) {
        return db.sql("SELECT coalesce(sum(b.size), 0) FROM unnest(?::text[]) AS h JOIN blocks b ON b.ns_id = ? AND b.hash = h")
                .params(hashes.toArray(String[]::new), ns)
                .query(Long.class).single();
    }

    public static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static OffsetDateTime at(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    /** The bytes don't hash to the name the client gave them. */
    public static class BadBlockException extends RuntimeException {
        BadBlockException(String name, String actual) {
            super("block named " + name + " hashes to " + actual);
        }
    }
}
