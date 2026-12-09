package com.example.feed;

import java.time.Clock;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The publish path's synchronous part (article 296): store the post and its outbox event in one
 * transaction, then add the post to recent:{author} inside the same request, so the author sees it on
 * their next feed load without waiting for fan-out (read-your-own-posts).
 */
@Component
class PostService {
    private final Posts posts;
    private final OutboxRelay outbox;
    private final FeedStore feeds;
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final Clock clock;

    PostService(Posts posts, OutboxRelay outbox, FeedStore feeds, JdbcClient db, TransactionTemplate tx, Clock clock) {
        this.posts = posts;
        this.outbox = outbox;
        this.feeds = feeds;
        this.db = db;
        this.tx = tx;
        this.clock = clock;
    }

    PostEvent publish(String author, String text, Audience audience, Long listId) {
        checkAudience(author, audience, listId);
        if (text == null || text.isBlank()) throw new IllegalArgumentException("text is required");
        PostEvent created = tx.execute(s -> {
            var now = clock.instant();
            long id = posts.insert(author, audience, listId, text, now);
            PostEvent e = new PostEvent(PostEvent.Type.CREATED, id, author, audience, listId, 1, now);
            outbox.append(e);
            return e;
        });
        feeds.addRecent(author, created.postId());
        return created;
    }

    /** Changes the text, the audience or both. An audience change is an AUDIENCE_CHANGED event. */
    PostEvent edit(String author, long postId, String text, Audience audience, Long listId) {
        return tx.execute(s -> {
            PostMeta m = ownLivePost(author, postId);
            Audience newAudience = audience != null ? audience : m.audience();
            Long newList = audience != null ? listId : m.listId();
            checkAudience(author, newAudience, newList);
            boolean audienceChanged = newAudience != m.audience() || !java.util.Objects.equals(newList, m.listId());
            int version = posts.update(postId, text, newAudience, newList);
            PostEvent e = new PostEvent(audienceChanged ? PostEvent.Type.AUDIENCE_CHANGED : PostEvent.Type.TEXT_EDITED,
                    postId, author, newAudience, newList, version, m.createdAt());
            outbox.append(e);
            return e;
        });
    }

    void delete(String author, long postId) {
        tx.executeWithoutResult(s -> {
            PostMeta m = ownLivePost(author, postId);
            posts.markDeleted(postId, clock.instant());
            outbox.append(new PostEvent(PostEvent.Type.DELETED, postId, author, m.audience(), m.listId(),
                    m.version(), m.createdAt()));
        });
    }

    private PostMeta ownLivePost(String author, long postId) {
        return posts.lockForUpdate(postId).filter(m -> m.authorId().equals(author) && !m.deleted())
                .orElseThrow(() -> new NotFoundException("no post " + postId + " by " + author));
    }

    private void checkAudience(String author, Audience audience, Long listId) {
        if (audience == null) throw new IllegalArgumentException("audience is required");
        if ((audience == Audience.LIST) != (listId != null))
            throw new IllegalArgumentException("list_id goes with audience type list, and only with it");
        if (listId != null && db.sql("SELECT count(*) FROM lists WHERE list_id = ? AND owner_id = ?")
                .params(listId, author).query(Integer.class).single() == 0)
            throw new IllegalArgumentException("list " + listId + " is not one of " + author + "'s lists");
    }
}
