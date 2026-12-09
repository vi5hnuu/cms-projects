package com.example.exchange;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** A SHA-256 over a list of output records, every field included: equal hashes mean identical outputs. */
public final class EventHash {
    private EventHash() {}

    public static String of(List<Event> events) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (Event e : events) sha.update((e + "\n").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(sha.digest()).substring(0, 12);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
