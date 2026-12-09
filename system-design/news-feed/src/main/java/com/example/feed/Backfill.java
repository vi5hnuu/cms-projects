package com.example.feed;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * When a connection starts, copy the other side's recent posts that the viewer may see into the
 * viewer's feed (article 296), so a new friend's feed isn't blank until their next post. Friendships are
 * backfilled both ways; following a pulled page needs nothing, the next feed build reads its list.
 */
@Component
class Backfill {
    private final FeedStore feeds;
    private final Posts posts;
    private final Graph graph;
    private final AudienceRule audience;
    private final FanoutPolicy policy;

    Backfill(FeedStore feeds, Posts posts, Graph graph, AudienceRule audience, FanoutPolicy policy) {
        this.feeds = feeds;
        this.posts = posts;
        this.graph = graph;
        this.audience = audience;
        this.policy = policy;
    }

    void onConnect(GraphEvent g) {
        switch (g.type()) {
            case FRIENDED -> {
                copyRecent(g.userId(), g.otherId(), Via.FRIEND);
                copyRecent(g.otherId(), g.userId(), Via.FRIEND);
            }
            case FOLLOWED -> {
                Source page = graph.source(g.otherId());
                if (!policy.pulled(page)) copyRecent(g.userId(), g.otherId(), Via.PAGE);   // pulled since: nothing to do
            }
        }
    }

    private void copyRecent(String viewer, String author, Via via) {
        Map<Long, PostMeta> meta = posts.meta(feeds.recent(author));
        ViewerGraph g = graph.forViewer(viewer);
        for (PostMeta m : meta.values()) {
            if (audience.allows(viewer, m, g)) {
                feeds.addAll(List.of(viewer), new FeedEntry(m.postId(), author, via, m.version()));
            }
        }
    }
}
