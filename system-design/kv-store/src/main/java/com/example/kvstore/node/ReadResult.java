package com.example.kvstore.node;

import java.util.List;

/**
 * A read: the live values (more than one = siblings to merge), the context to send with the next write, the
 * replicas asked, and the replicas that were stale and got repaired before the answer.
 */
public record ReadResult(String coordinator, List<String> values, String context, List<String> askedReplicas,
                         List<String> repairedReplicas) {
}
