package com.example.video;

import java.security.SecureRandom;
import java.util.Base64;

/** Random, unguessable IDs: a video ID is 11 base64url characters (66 bits), like article 304's Vb3xQ9kLm2A. */
final class Ids {
    private static final SecureRandom RANDOM = new SecureRandom();

    static String videoId() {
        return random(9).substring(0, 11);   // 9 bytes = 12 characters; keep 11 (66 bits)
    }

    static String uploadId() {
        return "up_" + random(6);
    }

    private static String random(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private Ids() {}
}
