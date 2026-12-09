package com.example.scheduler;

import java.util.OptionalLong;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * One timer owns each shard through a lease row in the same database as the schedules (article 360, deep dive 1).
 * Expiry is decided by the database's clock; every acquisition raises the token, the fencing token.
 */
@Repository
public class ShardLeases {
    public static final int LEASE_SECONDS = 10;

    private final JdbcClient db;

    public ShardLeases(JdbcClient db) {
        this.db = db;
    }

    /** Take the shard if its lease has expired. Returns the new token, larger than any earlier owner's. */
    public OptionalLong tryAcquire(int shard, String owner) {
        return db.sql("""
                UPDATE shard_leases
                SET owner = ?, token = token + 1, expires_at = now() + make_interval(secs => ?)
                WHERE shard = ? AND expires_at < now()
                RETURNING token""")
            .params(owner, LEASE_SECONDS, shard)
            .query(Long.class).optional()
            .map(OptionalLong::of).orElse(OptionalLong.empty());
    }

    public boolean renew(int shard, long token) {
        return db.sql("UPDATE shard_leases SET expires_at = now() + make_interval(secs => ?) WHERE shard = ? AND token = ?")
            .params(LEASE_SECONDS, shard, token)
            .update() == 1;
    }

    /** Clean hand-over: the next node can take the shard at once. */
    public void release(int shard, long token) {
        db.sql("UPDATE shard_leases SET expires_at = now() WHERE shard = ? AND token = ?").params(shard, token).update();
    }

    /**
     * The fence, run first inside the fire transaction. FOR SHARE also makes a takeover (an UPDATE of this row)
     * wait until the running fire transaction ends, so check and write can't interleave.
     */
    public void requireCurrent(int shard, long token) {
        long current = db.sql("SELECT token FROM shard_leases WHERE shard = ? FOR SHARE")
            .param(shard).query(Long.class).single();
        if (current != token) {
            throw new StaleLeaseException(shard, token);
        }
    }
}
