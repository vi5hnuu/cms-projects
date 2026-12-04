package com.example.kvstore.node;

/** The write was sent but fewer than W replicas answered in time: its outcome is unknown. */
public class WriteTimeout extends RuntimeException {
    public WriteTimeout(String key, int acks, int w) {
        super("write of " + key + " got " + acks + " of " + w + " acknowledgments in time; outcome unknown");
    }
}
