package com.example.kvstore.node;

import java.util.List;

/** A successful write: who coordinated it, where the copies went, how many answered, and the new context. */
public record PutResult(String coordinator, List<String> sentTo, int acks, String context) {
}
