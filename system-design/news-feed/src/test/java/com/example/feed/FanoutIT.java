package com.example.feed;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** The publish path: push to the audience, idempotent and capped feeds, pages pulled above the threshold. */
class FanoutIT extends IntegrationTest {

    @Test
    void aPersonsPostIsPushedOnlyToFriendsInTheAudience() {
        Cast c = cast();
        long garden = post(c.mira(), Audience.PUBLIC, "Garden open day on Saturday");
        long moving = post(c.mira(), Audience.FRIENDS, "Moving house next month");
        long interview = listPost(c.mira(), c.closeFriends(), "Job interview tomorrow");
        post(c.mira(), Audience.ONLY_ME, "Draft: packing list");

        assertThat(stored(c.tomas())).isEmpty();                    // nothing before the fan-out runs
        fanout();

        assertThat(stored(c.tomas())).containsExactly(interview, moving, garden);
        assertThat(stored(c.jun())).containsExactly(moving, garden);
        assertThat(stored(c.ren())).isEmpty();                      // blocked by Mira: never written
        assertThat(stored(c.ola())).isEmpty();                      // not a friend
        assertThat(stored(c.mira())).isEmpty();                     // authors read their own recent list
    }

    @Test
    void theAuthorSeesTheirPostBeforeAnyFanout() {
        Cast c = cast();
        long garden = post(c.mira(), Audience.PUBLIC, "Garden open day on Saturday");
        long draft = post(c.mira(), Audience.ONLY_ME, "Draft: packing list");
        assertThat(lanes.pending(Lanes.FRESH)).isZero();            // still in the outbox
        assertThat(latest(c.mira())).containsExactly(draft, garden);
        assertThat(feed.read(c.mira(), "ranked", 20, null).items()).allMatch(i -> i.reason().equals("own"));
    }

    @Test
    void replayingAFanoutTaskWritesNothingNew() {
        Cast c = cast();
        long id = post(c.mira(), Audience.FRIENDS, "Moving house next month");
        PostEvent created = new PostEvent(PostEvent.Type.CREATED, id, c.mira(), Audience.FRIENDS, null, 1, START);
        worker.onPost(created);
        List<FeedEntry> once = feeds.feed(c.tomas());
        worker.onPost(created);                                     // a worker crashed and the task ran again
        worker.onPost(created);
        assertThat(feeds.feed(c.tomas())).isEqualTo(once).hasSize(1);
    }

    @Test
    void feedsKeepTheNewest500Entries() {
        String reader = user("reader" + System.nanoTime());
        LongStream.rangeClosed(1, 510).forEach(i ->
                feeds.addAll(List.of(reader), new FeedEntry(1_000_000 + i, "someone", Via.FRIEND, 1)));
        List<Long> kept = stored(reader);
        assertThat(kept).hasSize(500);
        assertThat(kept.getFirst()).isEqualTo(1_000_510L);
        assertThat(kept.getLast()).isEqualTo(1_000_011L);            // the 10 oldest were trimmed
    }

    @Test
    void aBigPageIsPulledAtReadTimeNotPushed() {
        // Test thresholds: pull above 3 followers, back to push below 2.
        String bakery = page("bakery"), weather = page("weather");
        List<String> fans = List.of(user("f1-" + bakery), user("f2-" + bakery), user("f3-" + bakery), user("f4-" + bakery));
        fans.subList(0, 2).forEach(f -> graph.follow(f, bakery));
        fans.forEach(f -> graph.follow(f, weather));
        fanout();

        long bread = post(bakery, Audience.PUBLIC, "Fresh rye today");
        long storm = post(weather, Audience.PUBLIC, "Storm warning");
        fanout();

        assertThat(stored(fans.get(0))).containsExactly(bread);     // small page: pushed
        fans.forEach(f -> assertThat(stored(f)).doesNotContain(storm));   // big page: in no feed at all
        assertThat(latest(fans.get(0))).containsExactly(storm, bread);    // yet every follower sees it
        assertThat(feed.read(fans.get(3), "latest", 20, null).items().getFirst().reason()).isEqualTo("page");
    }

    @Test
    void aPageGoingBackToPushIsStillPulledForThreeDays() {
        String page = page("cafe");
        List<String> fans = List.of(user("g1-" + page), user("g2-" + page), user("g3-" + page), user("g4-" + page));
        fans.forEach(f -> graph.follow(f, page));                   // 4 followers: pulled
        long whilePulled = post(page, Audience.PUBLIC, "Posted while pulled");
        fanout();
        assertThat(stored(fans.get(0))).isEmpty();

        graph.unfollow(fans.get(3), page);                          // 3, then 2: still pulled (hysteresis)
        graph.unfollow(fans.get(2), page);
        assertThat(db.sql("SELECT pulled FROM pages WHERE page_id = ?").param(page).query(Boolean.class).single()).isTrue();
        graph.unfollow(fans.get(1), page);                          // 1: below 2, back to push
        long whilePushed = post(page, Audience.PUBLIC, "Posted after the switch");
        fanout();

        assertThat(stored(fans.get(0))).containsExactly(whilePushed);
        assertThat(latest(fans.get(0))).containsExactly(whilePushed, whilePulled);   // old post still read from recent:{page}

        clock.advance(GraphChanges.KEEP_PULLING.plus(Duration.ofSeconds(1)));
        assertThat(latest(fans.get(0))).containsExactly(whilePushed);
    }
}
