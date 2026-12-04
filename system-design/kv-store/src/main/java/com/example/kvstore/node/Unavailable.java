package com.example.kvstore.node;

/** Known in advance: too few live nodes to reach the requested W or R. Nothing was written. */
public class Unavailable extends RuntimeException {
    public Unavailable(String message) {
        super(message);
    }
}
