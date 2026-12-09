package com.example.objectstore;

import java.io.InputStream;
import java.time.Clock;
import org.springframework.stereotype.Service;

/** PUT, GET and DELETE of one object. The PUT shows the design's central rule: bytes first, metadata last. */
@Service
public class ObjectStore {
    private final DataPath dataPath;
    private final MetadataService metadata;
    private final Clock clock;

    public ObjectStore(DataPath dataPath, MetadataService metadata, Clock clock) {
        this.dataPath = dataPath;
        this.metadata = metadata;
        this.clock = clock;
    }

    /** {@code expectedCrc32c} is the client's x-amz-checksum-crc32c header, or null. */
    public PutResult put(String bucket, String key, InputStream body, Precondition cond, String expectedCrc32c) {
        ObjectId id = ObjectId.random(clock);                       // never reused, so bytes are immutable
        StoredBytes stored = dataPath.write(id, body);              // segments to the six data nodes
        if (expectedCrc32c != null && !stored.crc32c().equals(expectedCrc32c)) {
            throw new BadDigestException();                         // nothing committed; bytes become garbage
        }
        ObjectVersion v = ObjectVersion.of(bucket, key, id, stored);
        metadata.commit(v, cond);                                   // atomic; throws PreconditionFailed -> 412
        return new PutResult(v.etag(), stored.crc32c());            // visible to every reader from here on
    }

    public ObjectVersion find(String bucket, String key) {
        return metadata.find(bucket, key).orElseThrow(() -> new NoSuchKeyException(bucket, key));
    }

    public byte[] readSegment(ObjectVersion v, int seq) {
        return dataPath.readSegment(v, seq);
    }

    public void delete(String bucket, String key) {
        metadata.delete(bucket, key);
    }
}
