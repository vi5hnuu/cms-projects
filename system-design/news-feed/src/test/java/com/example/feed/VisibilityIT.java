package com.example.feed;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Article 296's guarantee: a change is effective on the next read, whatever the feed store still holds.
 * Cleanup on the changes lane only tidies up.
 */
class VisibilityIT extends IntegrationTest {

    @Test
    void narrowingHidesThePostOnTheNextReadBeforeCleanupRuns() {
        Cast c = cast();
        long moving = post(c.mira(), Audience.FRIENDS, "Moving house next month");
        fanout();
        assertThat(latest(c.jun())).containsExactly(moving);

        posts.edit(c.mira(), moving, null, Audience.LIST, c.closeFriends());    // version 2
        assertThat(feeds.feed(c.jun())).extracting(FeedEntry::audienceVersion).containsExactly(1);  // stale entry
        assertThat(latest(c.jun())).isEmpty();                                   // dropped by version mismatch
        assertThat(latest(c.tomas())).containsExactly(moving);                   // full rule: on the list

        fanout();                                                                // the changes lane cleans up
        assertThat(stored(c.jun())).isEmpty();
        assertThat(feeds.feed(c.tomas())).extracting(FeedEntry::audienceVersion).containsExactly(2);
    }

    @Test
    void wideningPushesThePostToTheNewlyIncludedFriends() {
        Cast c = cast();
        long interview = listPost(c.mira(), c.closeFriends(), "Job interview tomorrow");
        fanout();
        assertThat(stored(c.jun())).isEmpty();

        posts.edit(c.mira(), interview, null, Audience.FRIENDS, null);
        fanout();
        assertThat(stored(c.jun())).containsExactly(interview);
        assertThat(latest(c.jun())).containsExactly(interview);
        assertThat(stored(c.ren())).isEmpty();                                   // the block still applies
    }

    @Test
    void removingSomeoneFromAListHidesItsPostsOnTheNextRead() {
        Cast c = cast();
        long interview = listPost(c.mira(), c.closeFriends(), "Job interview tomorrow");
        long moving = post(c.mira(), Audience.FRIENDS, "Moving house next month");
        fanout();
        assertThat(latest(c.tomas())).containsExactly(moving, interview);

        graph.removeFromList(c.mira(), c.closeFriends(), c.tomas());          // no post was edited
        assertThat(feeds.feed(c.tomas())).extracting(FeedEntry::audienceVersion).containsExactly(1, 1);  // stale
        assertThat(latest(c.tomas())).containsExactly(moving);                 // version 2 now: full rule says no

        fanout();                                                              // cleanup, as for a narrowing
        assertThat(stored(c.tomas())).containsExactly(moving);

        graph.addToList(c.mira(), c.closeFriends(), c.jun());                  // and adding works like widening
        fanout();
        assertThat(stored(c.jun())).containsExactly(moving, interview);
        assertThat(latest(c.jun())).containsExactly(moving, interview);
    }

    @Test
    void textEditsChangeWhatIsShownWithoutTouchingFeeds() {
        Cast c = cast();
        long garden = post(c.mira(), Audience.FRIENDS, "Garden open day on Saturday");
        fanout();
        posts.edit(c.mira(), garden, "Garden open day on Sunday", null, null);
        assertThat(relay.runOnce()).isEqualTo(1);                                // routed, but to no lane
        assertThat(lanes.pending(Lanes.CHANGES) + lanes.pending(Lanes.FRESH)).isZero();
        assertThat(feed.read(c.jun(), "latest", 20, null).items().getFirst().post().text())
                .isEqualTo("Garden open day on Sunday");                        // version 2 vs entry 1: full rule passes
    }

    @Test
    void aDeletedPostIsSkippedWhenAnOlderSnapshotIsServed() {
        Cast c = cast();
        long[] p = new long[5];
        for (int i = 0; i < 5; i++) p[i] = post(c.mira(), Audience.FRIENDS, "post " + i);
        fanout();
        FeedPage first = feed.read(c.tomas(), "ranked", 2, null);               // snapshot of 5, built now
        assertThat(ids(first)).containsExactly(p[4], p[3]);

        posts.delete(c.mira(), p[2]);                                            // on page 2 of the snapshot
        FeedPage second = feed.read(c.tomas(), "ranked", 2, first.nextCursor());
        assertThat(ids(second)).containsExactly(p[1], p[0]);                     // skipped and filled
        assertThat(second.nextCursor()).isNull();
        assertThat(latest(c.mira())).doesNotContain(p[2]);                       // gone for its author too
    }

    @Test
    void aBlockHidesEverythingFromTheNextReadEvenPublicPosts() {
        Cast c = cast();
        long garden = post(c.mira(), Audience.PUBLIC, "Garden open day on Saturday");
        clock.advance(java.time.Duration.ofHours(12));                          // ranks below Jun's own post
        long jun = post(c.jun(), Audience.FRIENDS, "Jun's own news");
        fanout();
        FeedPage before = feed.read(c.jun(), "ranked", 1, null);                 // snapshot: [jun, garden]
        assertThat(ids(before)).containsExactly(jun);
        graph.block(c.jun(), c.mira());                                          // Jun blocks Mira

        assertThat(latest(c.jun())).containsExactly(jun);
        assertThat(latest(c.mira())).containsExactly(garden);                    // works both ways
        assertThat(stored(c.jun())).contains(garden);                            // the entry is still there
        FeedPage next = feed.read(c.jun(), "ranked", 5, before.nextCursor());    // and an old snapshot can't leak it
        assertThat(ids(next)).isEmpty();
    }

    @Test
    void unfriendAndMuteHideOnTheNextRead() {
        Cast c = cast();
        long moving = post(c.mira(), Audience.FRIENDS, "Moving house next month");
        fanout();
        graph.unfriend(c.tomas(), c.mira());
        graph.mute(c.jun(), c.mira());
        assertThat(latest(c.tomas())).doesNotContain(moving);                    // stillConnected fails
        assertThat(latest(c.jun())).doesNotContain(moving);                      // muted
    }

    @Test
    void pulledPostsAlwaysGetTheFullRule() {
        String page = page("club");
        for (int i = 0; i < 4; i++) graph.follow(user("h" + i + "-" + page), page);   // pulled
        String fan = "h0-" + page;
        long open = post(page, Audience.PUBLIC, "Open to all");
        post(page, Audience.ONLY_ME, "Draft schedule");                          // no fan-out decision to reuse
        assertThat(latest(fan)).containsExactly(open);
    }
}
