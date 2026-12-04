package com.example.crawler.url;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** The URL key of article 289: the first 8 bytes of SHA-256 of the normalized URL, as a 64-bit number. */
public final class Fingerprint {
    private Fingerprint() {}

    public static long of(String normalizedUrl) {
        return ByteBuffer.wrap(sha256(normalizedUrl.getBytes(StandardCharsets.UTF_8))).getLong();
    }

    public static String hex(long fp) {
        return HexFormat.of().toHexDigits(fp);
    }

    public static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
