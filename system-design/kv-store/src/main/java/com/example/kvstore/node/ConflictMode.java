package com.example.kvstore.node;

/** How concurrent writes to one key are resolved. */
public enum ConflictMode {
    /** Last write wins: the highest timestamp survives, the others are silently lost. */
    LWW,
    /** Dotted version vectors: concurrent writes are all kept as siblings until a write that saw them. */
    VV
}
