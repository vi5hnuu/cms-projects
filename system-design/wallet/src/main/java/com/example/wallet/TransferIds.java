package com.example.wallet;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The server derives the transfer ID from the sender's wallet and the Idempotency-Key, so every
 * retry of one request names the same transfer without a lookup, and one client's keys can't
 * collide with another wallet's transfers.
 */
public final class TransferIds {
    private TransferIds() {}

    public static String transfer(String fromWallet, String idempotencyKey) {
        return "tr_" + hash(fromWallet + "\n" + idempotencyKey);
    }

    public static String topUp(String wallet, String idempotencyKey) {
        return "tu_" + hash(wallet + "\n" + idempotencyKey);
    }

    private static String hash(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 10);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
