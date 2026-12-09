package com.example.feed;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * The opaque cursor of article 295. Ranked mode: a feed session and a position in its snapshot.
 * Latest mode: the ID of the last post shown (keyset), the next page is everything older.
 */
record Cursor(String session, int position, long before) {
    static Cursor ranked(String session, int position) {
        return new Cursor(session, position, 0);
    }

    static Cursor latest(long before) {
        return new Cursor(null, 0, before);
    }

    boolean isRanked() {
        return session != null;
    }

    String encode() {
        String raw = isRanked() ? "r:" + session + ":" + position : "l:" + before;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    static Cursor decode(String text) {
        try {
            String[] p = new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8).split(":");
            if (p.length == 3 && p[0].equals("r") && Integer.parseInt(p[2]) >= 0) return ranked(p[1], Integer.parseInt(p[2]));
            if (p.length == 2 && p[0].equals("l")) return latest(Long.parseLong(p[1]));
        } catch (IllegalArgumentException e) {   // bad base64 or a bad number
            // fall through
        }
        throw new IllegalArgumentException("cursor is not valid; pass back next_cursor unchanged");
    }
}
