package com.example.shortener.codes;

import com.example.shortener.AppProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * A keyed shuffle of all 62^8 codes (article 287): a 4-round, 48-bit Feistel network with an
 * HMAC-SHA256 round function, plus cycle walking to stay below 62^8. Consecutive IDs map to
 * unrelated-looking codes, no two IDs share a code, and the mapping can be reversed.
 * It is the same construction as the article's Python program and gives the same codes.
 * Production would use a vetted format-preserving encryption mode (NIST SP 800-38G FF1).
 */
@Component
public class CodePermutation {
    private static final int HALF = 24;
    private static final long MASK = (1L << HALF) - 1;
    private static final int ROUNDS = 4;

    private final Mac prototype;

    @Autowired
    public CodePermutation(AppProperties props) {
        this(props.codeKey());
    }

    public CodePermutation(String key) {
        try {
            prototype = Mac.getInstance("HmacSHA256");
            prototype.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** ID -> number below 62^8 that becomes the code. */
    public long permute(long id) {
        return walk(id, false);
    }

    /** Number below 62^8 (a decoded code) -> the ID it was made from. */
    public long unpermute(long n) {
        return walk(n, true);
    }

    // Cycle walking: the Feistel network permutes 0 .. 2^48 - 1; re-apply it until the value
    // lands inside 0 .. 62^8 - 1 (about 1.3 applications on average).
    private long walk(long n, boolean decrypt) {
        if (n < 0 || n >= Base62.SPACE) throw new IllegalArgumentException("outside the code space: " + n);
        do {
            n = feistel(n, decrypt);
        } while (n >= Base62.SPACE);
        return n;
    }

    private long feistel(long x, boolean decrypt) {
        long left = x >>> HALF, right = x & MASK;
        if (!decrypt) {
            for (int round = 0; round < ROUNDS; round++) {
                long next = left ^ f(round, right);
                left = right;
                right = next;
            }
        } else {
            for (int round = ROUNDS - 1; round >= 0; round--) {
                long prev = right ^ f(round, left);
                right = left;
                left = prev;
            }
        }
        return (left << HALF) | right;
    }

    /** Round function: a keyed hash of one 24-bit half, cut to 24 bits. */
    private long f(int round, long half) {
        byte[] input = {(byte) round, (byte) (half >>> 16), (byte) (half >>> 8), (byte) half};
        byte[] mac;
        try {
            mac = ((Mac) prototype.clone()).doFinal(input);
        } catch (CloneNotSupportedException e) {
            throw new IllegalStateException(e);
        }
        return ((mac[0] & 0xFFL) << 16) | ((mac[1] & 0xFFL) << 8) | (mac[2] & 0xFFL);
    }
}
