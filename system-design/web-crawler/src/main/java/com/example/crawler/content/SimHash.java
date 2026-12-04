package com.example.crawler.content;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SimHash (article 290): every 3-word shingle of the text votes on the 64 bits of the fingerprint, so similar
 * texts get fingerprints that differ in few bits. Same algorithm and hash as the article's Python.
 */
public final class SimHash {
    private static final Pattern WORD = Pattern.compile("[a-z0-9]+");
    private static final int K = 3;

    private SimHash() {}

    public static long of(String text) {
        int[] votes = new int[64];
        for (String shingle : shingles(text)) {
            long x = ByteBuffer.wrap(Blake2b.hash(shingle.getBytes(StandardCharsets.UTF_8), 8)).getLong();
            for (int b = 0; b < 64; b++) votes[b] += ((x >>> b) & 1) == 1 ? 1 : -1;
        }
        long fp = 0;
        for (int b = 0; b < 64; b++) if (votes[b] > 0) fp |= 1L << b;
        return fp;
    }

    /** Hamming distance: the number of differing bits. */
    public static int distance(long a, long b) {
        return Long.bitCount(a ^ b);
    }

    /** The four 16-bit blocks: two fingerprints within 3 bits share at least one (the pigeonhole lookup trick). */
    public static int block(long fp, int i) {
        return (int) ((fp >>> (16 * i)) & 0xFFFF);
    }

    static Set<String> shingles(String text) {
        Matcher m = WORD.matcher(text.toLowerCase(Locale.ROOT));
        java.util.List<String> words = new java.util.ArrayList<>();
        while (m.find()) words.add(m.group());
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i + K <= words.size(); i++) out.add(String.join(" ", words.subList(i, i + K)));
        return out;
    }
}
