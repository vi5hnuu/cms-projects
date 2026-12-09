package com.example.objectstore;

/** One metadata record: the key points at an object ID, and the segment layout follows from size and segment size. */
public record ObjectVersion(String bucket, String key, ObjectId objectId, long size, int segmentSize, String etag, String crc32c) {

    public static ObjectVersion of(String bucket, String key, ObjectId id, StoredBytes stored) {
        return new ObjectVersion(bucket, key, id, stored.size(), stored.segmentSize(), stored.etag(), stored.crc32c());
    }

    public int segments() {
        return (int) ((size + segmentSize - 1) / segmentSize);
    }

    public int segmentLength(int seq) {
        return (int) Math.min(segmentSize, size - (long) seq * segmentSize);
    }
}
