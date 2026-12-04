package com.example.kvstore.model;

/**
 * One stored version of a key's value.
 *
 * @param value     the value, or null for a deletion marker (tombstone)
 * @param dot       the write that created it in version-vector mode; null in last-write-wins mode
 * @param timestamp last-write-wins timestamp (the client's or the coordinator's clock, in ms)
 * @param writer    the coordinator that accepted the write (breaks timestamp ties)
 * @param writtenAt coordinator clock when written, used to purge tombstones after a grace period
 * @param expiresAt 0 for no TTL, else the time (ms) after which the value counts as absent
 */
public record Sibling(String value, Dot dot, long timestamp, String writer, long writtenAt, long expiresAt) {

    public boolean tombstone() {
        return value == null;
    }

    /** A value a read returns: not deleted and not expired. */
    public boolean liveAt(long now) {
        return value != null && (expiresAt == 0 || now < expiresAt);
    }

    /**
     * A deleted or expired version may be dropped from disk only after a grace period, so that repair
     * has time to spread the deletion first; otherwise an old copy elsewhere would come back.
     */
    public boolean purgeableAt(long now, long graceMillis) {
        if (value == null) {
            return writtenAt + graceMillis <= now;
        }
        return expiresAt != 0 && expiresAt + graceMillis <= now;
    }
}
