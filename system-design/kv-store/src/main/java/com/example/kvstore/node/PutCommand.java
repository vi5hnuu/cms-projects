package com.example.kvstore.node;

/**
 * A client write. value null = delete (a tombstone). context = what the client last read (version-vector
 * mode). w = acknowledgments to wait for. ttlSeconds and timestamp are optional (timestamp: the writer's
 * own last-write-wins clock; the coordinator's clock is used when it is absent).
 */
public record PutCommand(String key, String value, String context, int w, Long ttlSeconds, Long timestamp) {
}
