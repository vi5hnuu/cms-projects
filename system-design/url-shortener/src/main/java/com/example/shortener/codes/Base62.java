package com.example.shortener.codes;

/** Base 62 with the alphabet 0-9, a-z, A-Z (so a = 10 and Z = 61), as in article 287. */
public final class Base62 {
    public static final String ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
    public static final int CODE_LENGTH = 8;
    /** 62^8 = 218,340,105,584,895 possible 8-character codes. */
    public static final long SPACE = pow62(CODE_LENGTH);

    private Base62() {}

    /** Encodes n in exactly {@code width} characters, padding with leading zeros. */
    public static String encode(long n, int width) {
        if (n < 0 || n >= pow62(width)) throw new IllegalArgumentException("does not fit in " + width + " characters: " + n);
        char[] out = new char[width];
        for (int i = width - 1; i >= 0; i--) {
            out[i] = ALPHABET.charAt((int) (n % 62));
            n /= 62;
        }
        return new String(out);
    }

    public static long decode(String s) {
        long n = 0;
        for (int i = 0; i < s.length(); i++) {
            int digit = ALPHABET.indexOf(s.charAt(i));
            if (digit < 0) throw new IllegalArgumentException("not base 62: " + s);
            n = n * 62 + digit;
        }
        return n;
    }

    /** Generated codes are exactly 8 letters and digits; aliases are never allowed that shape. */
    public static boolean isGeneratedShape(String code) {
        if (code.length() != CODE_LENGTH) return false;
        for (int i = 0; i < code.length(); i++) {
            if (ALPHABET.indexOf(code.charAt(i)) < 0) return false;
        }
        return true;
    }

    private static long pow62(int width) {
        long p = 1;
        for (int i = 0; i < width; i++) p *= 62;
        return p;
    }
}
