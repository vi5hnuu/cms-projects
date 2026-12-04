package com.example.shortener.links;

import com.example.shortener.codes.Base62;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class LinkRepository {
    private final JdbcClient db;
    private final Clock clock;

    public LinkRepository(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    /**
     * INSERT ... ON CONFLICT DO NOTHING RETURNING (article 286): true if the row was created,
     * false if the code, or for an alias a case variant of it, already exists. The database
     * decides, so two customers racing for one alias can't both win.
     */
    public boolean insertIfAbsent(String code, String longUrl, long ownerId, Instant expiresAt) {
        return db.sql("""
                INSERT INTO links (code, long_url, owner_id, is_alias, created_at, expires_at)
                VALUES (:code, :url, :owner, :alias, :now, :expires)
                ON CONFLICT DO NOTHING
                RETURNING code""")
                .param("code", code)
                .param("url", longUrl)
                .param("owner", ownerId)
                .param("alias", !Base62.isGeneratedShape(code))   // the shape tells them apart
                .param("now", Timestamp.from(clock.instant()))
                .param("expires", expiresAt == null ? null : Timestamp.from(expiresAt))
                .query(String.class).optional().isPresent();
    }

    public Link find(String code) {
        return findOptional(code).orElseThrow(ApiException::notFound);
    }

    public Optional<Link> findOptional(String code) {
        return db.sql("SELECT * FROM links WHERE code = :code").param("code", code).query(LinkRepository::map).optional();
    }

    /** Owner-only access: someone else's link looks exactly like a missing one. */
    public Link findOwned(String code, long ownerId) {
        return findOptional(code).filter(l -> l.ownerId() == ownerId && l.status() != LinkStatus.DELETED)
                .orElseThrow(ApiException::notFound);
    }

    /** Newest first, keyset-paginated on (created_at, code) so new links never shift pages. */
    public List<Link> listByOwner(long ownerId, Instant beforeCreatedAt, String beforeCode, int limit) {
        return db.sql("""
                SELECT * FROM links
                WHERE owner_id = :owner AND status <> 'deleted'
                  AND (CAST(:at AS timestamptz) IS NULL OR (created_at, code) < (CAST(:at AS timestamptz), CAST(:code AS text)))
                ORDER BY created_at DESC, code DESC
                LIMIT :limit""")
                .param("owner", ownerId)
                .param("at", beforeCreatedAt == null ? null : Timestamp.from(beforeCreatedAt))
                .param("code", beforeCode)
                .param("limit", limit)
                .query(LinkRepository::map).list();
    }

    public void updateStatus(String code, LinkStatus status) {
        db.sql("UPDATE links SET status = :status WHERE code = :code")
                .param("status", status.db()).param("code", code).update();
    }

    public void updateExpiry(String code, Instant expiresAt) {
        db.sql("UPDATE links SET expires_at = :expires WHERE code = :code")
                .param("expires", expiresAt == null ? null : Timestamp.from(expiresAt)).param("code", code).update();
    }

    private static Link map(ResultSet rs, int row) throws SQLException {
        Timestamp expires = rs.getTimestamp("expires_at");
        return new Link(rs.getString("code"), rs.getString("long_url"), rs.getLong("owner_id"),
                rs.getBoolean("is_alias"), rs.getTimestamp("created_at").toInstant(),
                expires == null ? null : expires.toInstant(), LinkStatus.fromDb(rs.getString("status")));
    }
}
