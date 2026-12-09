package com.example.idgen;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The id_workers table in PostgreSQL: claim and renew node numbers. Lease times use the store's
 * now(), so node clocks never decide who holds a number; node clocks only write the deadlines.
 */
@Repository
public class LeaseStore {
    private final JdbcClient jdbc;

    public LeaseStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** What a claim returns: the number, its new generation, not_before and the store's clock. */
    public record Claimed(int node, long generation, long notBeforeMs, long storeNowMs) {}

    /**
     * Takes the number that has been free longest, skipping numbers whose lease expired less than
     * 60 s ago (quarantine), and records the claimer's deadline at once. Empty if none is free.
     */
    public Optional<Claimed> claim(int region, String holder, long deadlineMs) {
        return jdbc.sql("""
                WITH prev AS (
                  SELECT region, worker, greatest(last_ms, deadline_ms) AS used_up_to FROM id_workers
                   WHERE region = :region AND expires_at + interval '60 s' <= now()
                   ORDER BY expires_at, worker LIMIT 1
                     FOR UPDATE SKIP LOCKED)
                UPDATE id_workers w
                   SET holder = :holder, generation = w.generation + 1, expires_at = now() + interval '60 s',
                       deadline_ms = greatest(w.deadline_ms, :deadline)
                  FROM prev
                 WHERE w.region = prev.region AND w.worker = prev.worker
                RETURNING w.worker, w.generation, prev.used_up_to + 1 AS not_before,
                          (extract(epoch FROM now()) * 1000)::bigint AS store_now""")
                .param("region", region).param("holder", holder).param("deadline", deadlineMs)
                .query((rs, n) -> new Claimed(rs.getInt("worker"), rs.getLong("generation"),
                        rs.getLong("not_before"), rs.getLong("store_now")))
                .optional();
    }

    /**
     * Extends the lease only if this generation still owns the number and the lease hasn't expired.
     * Returns the store's clock (epoch ms) on success, empty if the lease is lost.
     */
    public Optional<Long> renew(int region, int node, long generation, long lastMs, long deadlineMs) {
        return jdbc.sql("""
                UPDATE id_workers
                   SET expires_at = now() + interval '60 s',
                       last_ms = greatest(last_ms, :lastMs), deadline_ms = greatest(deadline_ms, :deadline)
                 WHERE region = :region AND worker = :node AND generation = :generation AND expires_at > now()
                RETURNING (extract(epoch FROM now()) * 1000)::bigint""")
                .param("region", region).param("node", node).param("generation", generation)
                .param("lastMs", lastMs).param("deadline", deadlineMs)
                .query(Long.class)
                .optional();
    }

    /** The store's clock in epoch ms, for the start-up offset check. */
    public long nowMs() {
        return jdbc.sql("SELECT (extract(epoch FROM now()) * 1000)::bigint").query(Long.class).single();
    }
}
