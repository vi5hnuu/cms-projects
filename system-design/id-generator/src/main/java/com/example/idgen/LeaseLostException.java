package com.example.idgen;

/** No node number, or its confirmed deadline has passed: this node may not issue IDs. */
public class LeaseLostException extends RuntimeException {
    public LeaseLostException() {
        super("no valid node-number lease");
    }
}
