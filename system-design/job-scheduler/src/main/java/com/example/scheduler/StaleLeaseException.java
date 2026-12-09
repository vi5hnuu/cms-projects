package com.example.scheduler;

/** The caller's lease token is no longer the current one: someone else owns the shard now. */
public class StaleLeaseException extends RuntimeException {
    public StaleLeaseException(int shard, long token) {
        super("shard " + shard + ": lease token " + token + " is stale");
    }
}
