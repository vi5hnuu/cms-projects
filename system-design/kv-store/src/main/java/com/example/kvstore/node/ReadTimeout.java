package com.example.kvstore.node;

/** Fewer than R replicas answered a read in time. */
public class ReadTimeout extends RuntimeException {
    public ReadTimeout(String message) {
        super(message);
    }
}
