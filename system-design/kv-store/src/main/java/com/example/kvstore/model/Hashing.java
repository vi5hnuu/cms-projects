package com.example.kvstore.model;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Stable 64-bit hashes: ring tokens, record digests and Merkle-tree nodes must agree on every node. */
public final class Hashing {

    private Hashing() {
    }

    /** First 8 bytes of SHA-256: uniform and identical on every machine (unlike String.hashCode, it isn't tiny). */
    public static long hash64(String s) {
        return hash64(s.getBytes(StandardCharsets.UTF_8));
    }

    public static long hash64(byte[] bytes) {
        try {
            return ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(bytes)).getLong();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A key's position on the ring. */
    public static long token(String key) {
        return hash64(key);
    }

    /** Hash of two child hashes (Merkle tree). */
    public static long combine(long left, long right) {
        return hash64(ByteBuffer.allocate(16).putLong(left).putLong(right).array());
    }
}
