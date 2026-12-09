package com.example.objectstore;

/** What the data path wrote for one object ID: total size, segment size, and checksums of the whole body. */
public record StoredBytes(long size, int segmentSize, String crc32c, String etag) {
}
