package com.example.feed;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * The read path (article 296): gather candidates from three sources, re-check visibility, rank once per
 * session and page through the snapshot (ranked), or page by post ID (latest).
 */
@Component
class FeedService {
    static final int MAX_CANDIDATES = 500;

    private final FeedStore feeds;
    private final SessionStore sessions;
    private final Graph graph;
    private final Posts posts;
    private final AudienceRule audience;
    private final Ranker ranker;
    private final Clock clock;

    FeedService(FeedStore feeds, SessionStore sessions, Graph graph, Posts posts, AudienceRule audience,
                Ranker ranker, Clock clock) {
        this.feeds = feeds;
        this.sessions = sessions;
        this.graph = graph;
        this.posts = posts;
        this.audience = audience;
        this.ranker = ranker;
        this.clock = clock;
    }

    FeedPage read(String viewer, String mode, int limit, String cursorText) {
        if (limit < 1 || limit > 50) throw new IllegalArgumentException("limit must be between 1 and 50");
        Cursor cursor = cursorText == null || cursorText.isBlank() ? null : Cursor.decode(cursorText);
        switch (mode) {
            case "latest" -> {
                if (cursor != null && cursor.isRanked()) throw new IllegalArgumentException("a ranked cursor in latest mode");
                return latest(viewer, limit, cursor == null ? Long.MAX_VALUE : cursor.before());
            }
            case "ranked" -> {
                if (cursor == null) return newSession(viewer, limit);
                if (!cursor.isRanked()) throw new IllegalArgumentException("a latest cursor in ranked mode");
                // An expired session starts a new one.
                return fromSnapshot(viewer, cursor.session(), cursor.position(), limit)
                        .orElseGet(() -> newSession(viewer, limit));
            }
            default -> throw new IllegalArgumentException("mode must be ranked or latest");
        }
    }

    /** feed:{viewer} + recent lists of pulled pages followed + recent:{viewer}, deduplicated, newest first. */
    List<FeedEntry> candidates(String viewer) {
        Map<Long, FeedEntry> byId = new LinkedHashMap<>();
        for (FeedEntry e : feeds.feed(viewer)) byId.putIfAbsent(e.postId(), e);
        for (String page : graph.pulledPagesFollowedBy(viewer)) {
            for (long id : feeds.recent(page)) byId.putIfAbsent(id, FeedEntry.pulled(id, page, Via.PAGE));
        }
        for (long id : feeds.recent(viewer)) byId.putIfAbsent(id, FeedEntry.pulled(id, viewer, Via.SELF));
        return byId.values().stream().sorted(Comparator.comparingLong(FeedEntry::postId).reversed()).toList();
    }

    /** The read-time re-check: runs on every build and on every page served from a snapshot. */
    List<FeedEntry> visible(String viewer, List<FeedEntry> cands) {
        ViewerGraph g = graph.forViewer(viewer);              // friends, follows, blocks, mutes: one read
        Map<Long, PostMeta> meta = posts.meta(ids(cands));    // deleted, version, audience: one batched read
        return cands.stream().filter(c -> {
            PostMeta m = meta.get(c.postId());
            if (m == null || m.deleted()) return false;                      // gone for everyone
            if (g.blockedEitherWay(c.authorId()) || g.muted(c.authorId())) return false;
            if (!g.stillConnected(c.authorId(), c.via())) return false;      // unfriended, unfollowed
            if (m.version() == c.audienceVersion()) return true;             // fan-out's decision still holds
            return audience.allows(viewer, m, g);                            // changed or never decided: decide now
        }).toList();
    }

    private FeedPage newSession(String viewer, int limit) {
        List<FeedEntry> ok = visible(viewer, candidates(viewer)).stream().limit(MAX_CANDIDATES).toList();
        Map<Long, java.time.Instant> created = posts.meta(ids(ok)).values().stream()
                .collect(Collectors.toMap(PostMeta::postId, PostMeta::createdAt));
        String session = sessions.create(ranker.rank(ok, created, clock.instant()));
        return fromSnapshot(viewer, session, 0, limit).orElseThrow();
    }

    /** A snapshot is an order, never a permission: every entry is re-checked as it is served. */
    private Optional<FeedPage> fromSnapshot(String viewer, String session, int from, int limit) {
        List<FeedEntry> served = new ArrayList<>();
        int pos = from;
        while (served.size() < limit) {
            Optional<List<FeedEntry>> chunk = sessions.read(session, pos, limit - served.size());
            if (chunk.isEmpty()) {
                if (pos == from) return Optional.empty();           // expired
                break;
            }
            if (chunk.get().isEmpty()) break;                       // end of the snapshot
            Set<Long> ok = Set.copyOf(ids(visible(viewer, chunk.get())));
            for (FeedEntry e : chunk.get()) {
                pos++;
                if (ok.contains(e.postId())) served.add(e);
            }
        }
        boolean more = sessions.read(session, pos, 1).map(l -> !l.isEmpty()).orElse(false);
        return Optional.of(page(served, more ? Cursor.ranked(session, pos).encode() : null, session));
    }

    private FeedPage latest(String viewer, int limit, long before) {
        List<FeedEntry> older = candidates(viewer).stream().filter(e -> e.postId() < before).toList();
        List<FeedEntry> ok = visible(viewer, older);
        List<FeedEntry> served = ok.stream().limit(limit).toList();
        String next = ok.size() > limit ? Cursor.latest(served.getLast().postId()).encode() : null;
        return page(served, next, null);
    }

    private FeedPage page(List<FeedEntry> entries, String next, String session) {
        Map<Long, FeedPage.Post> hydrated = posts.hydrate(ids(entries));
        List<FeedPage.Item> items = entries.stream().filter(e -> hydrated.containsKey(e.postId()))
                .map(e -> new FeedPage.Item(hydrated.get(e.postId()), e.via().reason)).toList();
        return new FeedPage(items, next, session);
    }

    static List<Long> ids(List<FeedEntry> entries) {
        return entries.stream().map(FeedEntry::postId).toList();
    }
}
