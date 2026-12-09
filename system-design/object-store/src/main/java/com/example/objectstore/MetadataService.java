package com.example.objectstore;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Keys -> object IDs, in PostgreSQL. The only mutable state in the store; {@link #commit} is the single atomic
 * step that makes an object visible.
 */
@Service
public class MetadataService {
    private static final String COLUMNS = "bucket, key, object_id, size, segment_size, etag, crc32c, committed_at";

    private final JdbcClient db;
    private final Clock clock;
    private final StoreConfig config;

    public MetadataService(JdbcClient db, Clock clock, StoreConfig config) {
        this.db = db;
        this.clock = clock;
        this.config = config;
    }

    /** Points the key at v's object ID, if the condition holds. Throws PreconditionFailedException (412) otherwise. */
    public void commit(ObjectVersion v, Precondition cond) {
        // The fence: object IDs embed their birth time and are never reused.
        if (v.objectId().bornAt().isBefore(clock.instant().minus(config.commitDeadline()))) {
            throw new CommitDeadlineExceededException(v.objectId());   // client retries with a new object ID
        }
        String values = "VALUES (:bucket, :key, :id, :size, :segmentSize, :etag, :crc32c, :now)";
        String sql;
        if (cond.ifNoneMatchAny()) {
            sql = "INSERT INTO objects (" + COLUMNS + ") " + values + " ON CONFLICT (bucket, key) DO NOTHING";
        } else if (cond.ifMatch() != null) {
            sql = """
                    UPDATE objects SET object_id = :id, size = :size, segment_size = :segmentSize, etag = :etag,
                                       crc32c = :crc32c, committed_at = :now
                    WHERE bucket = :bucket AND key = :key AND etag = :ifMatch""";
        } else {
            sql = "INSERT INTO objects (" + COLUMNS + ") " + values + """
                     ON CONFLICT (bucket, key) DO UPDATE SET object_id = EXCLUDED.object_id, size = EXCLUDED.size,
                        segment_size = EXCLUDED.segment_size, etag = EXCLUDED.etag, crc32c = EXCLUDED.crc32c,
                        committed_at = EXCLUDED.committed_at""";
        }
        int rows = db.sql(sql)
                .param("bucket", v.bucket()).param("key", v.key()).param("id", v.objectId().uuid())
                .param("size", v.size()).param("segmentSize", v.segmentSize()).param("etag", v.etag())
                .param("crc32c", v.crc32c()).param("now", Timestamp.from(clock.instant()))
                .param("ifMatch", cond.ifMatch())
                .update();
        if (rows == 0) throw new PreconditionFailedException();   // the condition was checked in the same statement
    }

    public Optional<ObjectVersion> find(String bucket, String key) {
        return db.sql("SELECT " + COLUMNS + " FROM objects WHERE bucket = ? AND key = ?")
                .params(bucket, key)
                .query((rs, n) -> new ObjectVersion(rs.getString("bucket"), rs.getString("key"),
                        new ObjectId(rs.getObject("object_id", UUID.class)), rs.getLong("size"),
                        rs.getInt("segment_size"), rs.getString("etag"), rs.getString("crc32c")))
                .optional();
    }

    /** DELETE only removes the mapping; the bytes become garbage for the sweeper. */
    public void delete(String bucket, String key) {
        db.sql("DELETE FROM objects WHERE bucket = ? AND key = ?").params(bucket, key).update();
    }

    /** Every object ID some key points at, from one statement, so from one consistent snapshot. */
    public Set<ObjectId> referencedObjectIds() {
        return new HashSet<>(db.sql("SELECT object_id FROM objects")
                .query((rs, n) -> new ObjectId(rs.getObject(1, UUID.class))).list());
    }
}
