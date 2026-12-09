package com.example.feed;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applies the lanes' tasks to the feed store (article 296 and 297): new posts are pushed to receivers in
 * batches of 1,000, audience changes and deletes are cleaned up, new connections are backfilled. Feed
 * writes are idempotent, so a task that fails half-way is simply run again.
 */
@Component
class FanoutWorker {
    private final Lanes lanes;
    private final Graph graph;
    private final FanoutPolicy policy;
    private final FeedStore feeds;
    private final Backfill backfill;

    FanoutWorker(Lanes lanes, Graph graph, FanoutPolicy policy, FeedStore feeds, Backfill backfill) {
        this.lanes = lanes;
        this.graph = graph;
        this.policy = policy;
        this.feeds = feeds;
        this.backfill = backfill;
    }

    /** Runs the next task in lane priority order; false if all lanes are empty. */
    @Transactional
    public boolean runOnce() {
        var task = lanes.claimNext();
        if (task.isEmpty()) return false;
        switch (task.get().event()) {
            case PostEvent e when e.type() == PostEvent.Type.CREATED -> onPost(e);
            case PostEvent e -> onChange(e);
            case GraphEvent g -> backfill.onConnect(g);
            default -> throw new IllegalStateException("unknown task " + task.get());
        }
        lanes.done(task.get());
        return true;
    }

    /** Lanes "fanout-fresh" and "fanout-late": a new post. */
    void onPost(PostEvent e) {
        Source src = graph.source(e.authorId());
        if (src.isPage() && policy.pulled(src)) return;      // big page: readers pull recent:{page}
        for (List<String> batch : graph.receivers(e).batches(1_000)) {   // audience and blocks applied here
            feeds.addAll(batch, FeedEntry.of(e, src));       // pipelined ZADD + trim to 500, idempotent
        }
    }

    /**
     * Lane "fanout-changes": cleanup, never the guarantee (the read-time check hides the post at once).
     * Everyone the post may have reached either keeps it with the new audience version, gets it for the
     * first time (a widened audience pushes to the difference), or loses it.
     */
    void onChange(PostEvent e) {
        Source src = graph.source(e.authorId());
        if (src.isPage() && policy.pulled(src)) return;      // nothing was pushed
        Set<String> keep = e.type() == PostEvent.Type.DELETED ? Set.of() : new HashSet<>(graph.receivers(e).ids());
        List<String> everyone = graph.connections(src);
        for (int i = 0; i < everyone.size(); i += 1_000) {
            List<String> batch = everyone.subList(i, Math.min(i + 1_000, everyone.size()));
            feeds.replace(batch.stream().filter(keep::contains).toList(), FeedEntry.of(e, src));
            feeds.remove(batch.stream().filter(u -> !keep.contains(u)).toList(), e.postId());
        }
    }
}
