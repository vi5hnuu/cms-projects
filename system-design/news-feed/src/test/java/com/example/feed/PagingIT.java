package com.example.feed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.beans.factory.annotation.Autowired;

/** Article 295's cursors: a ranked session snapshot and a Latest keyset; a new post never shifts pages. */
class PagingIT extends IntegrationTest {
    @Autowired StringRedisTemplate redis;

    /** Six friends posts for Tomas (from Mira and Jun), a minute apart. */
    List<Long> sixPosts(Cast c) {
        friends(c.tomas(), c.jun());
        List<Long> ids = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            ids.addFirst(post(i % 2 == 0 ? c.mira() : c.jun(), Audience.FRIENDS, "post " + i));
            clock.advance(Duration.ofMinutes(1));
        }
        fanout();
        return ids;                                                  // newest first
    }

    @Test
    void rankedPagesComeFromTheSnapshotSoANewPostCausesNoRepeatsOrSkips() {
        Cast c = cast();
        List<Long> six = sixPosts(c);

        FeedPage page1 = feed.read(c.tomas(), "ranked", 3, null);
        long x = post(c.mira(), Audience.FRIENDS, "X: arrives between the pages");
        fanout();
        FeedPage page2 = feed.read(c.tomas(), "ranked", 3, page1.nextCursor());

        assertThat(page2.feedSession()).isEqualTo(page1.feedSession());
        List<Long> seen = new ArrayList<>(ids(page1));
        seen.addAll(ids(page2));
        assertThat(seen).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(six);
        assertThat(page2.nextCursor()).isNull();
        assertThat(ids(feed.read(c.tomas(), "ranked", 3, null))).contains(x);   // a new session shows X
    }

    @Test
    void latestPagesByPostIdSoNewPostsNeverShiftOlderPages() {
        Cast c = cast();
        List<Long> six = sixPosts(c);
        FeedPage page1 = feed.read(c.tomas(), "latest", 4, null);
        assertThat(ids(page1)).containsExactlyElementsOf(six.subList(0, 4));
        assertThat(page1.feedSession()).isNull();

        post(c.mira(), Audience.FRIENDS, "new on top");
        fanout();
        FeedPage page2 = feed.read(c.tomas(), "latest", 4, page1.nextCursor());
        assertThat(ids(page2)).containsExactlyElementsOf(six.subList(4, 6));
        assertThat(page2.nextCursor()).isNull();
    }

    @Test
    void anExpiredSessionStartsANewOne() {
        Cast c = cast();
        sixPosts(c);
        FeedPage page1 = feed.read(c.tomas(), "ranked", 2, null);
        redis.delete("session:" + page1.feedSession());              // 30 minutes passed
        FeedPage again = feed.read(c.tomas(), "ranked", 2, page1.nextCursor());
        assertThat(again.feedSession()).isNotEqualTo(page1.feedSession());
        assertThat(ids(again)).isEqualTo(ids(page1));
    }

    @Test
    void cursorsBelongToTheirMode() {
        Cast c = cast();
        sixPosts(c);
        String ranked = feed.read(c.tomas(), "ranked", 2, null).nextCursor();
        String latest = feed.read(c.tomas(), "latest", 2, null).nextCursor();
        assertThatThrownBy(() -> feed.read(c.tomas(), "latest", 2, ranked)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> feed.read(c.tomas(), "ranked", 2, latest)).isInstanceOf(IllegalArgumentException.class);
    }
}
