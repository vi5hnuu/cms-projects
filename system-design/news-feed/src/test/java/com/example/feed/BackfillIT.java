package com.example.feed;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Article 296's backfill: a new connection brings recent posts the viewer may see, both ways. */
class BackfillIT extends IntegrationTest {

    @Test
    void newFriendsGetEachOthersRecentPostsBothWays() {
        Cast c = cast();
        long garden = post(c.mira(), Audience.PUBLIC, "Garden open day on Saturday");
        long moving = post(c.mira(), Audience.FRIENDS, "Moving house next month");
        long interview = listPost(c.mira(), c.closeFriends(), "Job interview tomorrow");
        long olaPublic = post(c.ola(), Audience.FRIENDS, "Ola's news for friends");
        post(c.ola(), Audience.ONLY_ME, "Ola's draft");
        fanout();
        assertThat(stored(c.ola())).isEmpty();

        graph.befriend(c.ola(), c.mira());
        assertThat(lanes.pending(Lanes.CHANGES)).isEqualTo(1);
        fanout();

        assertThat(stored(c.ola())).containsExactly(moving, garden);            // not the list post
        assertThat(stored(c.mira())).containsExactly(olaPublic);                // not the draft
        assertThat(latest(c.ola())).contains(moving, garden).doesNotContain(interview);
    }

    @Test
    void followingAPushedPageBackfillsAPulledPageNeedsNothing() {
        String bakery = page("bakery");
        long bread = post(bakery, Audience.PUBLIC, "Fresh rye today");
        String fan = user("fan-" + bakery);
        graph.follow(fan, bakery);
        fanout();
        assertThat(stored(fan)).containsExactly(bread);

        String weather = page("weather");
        List.of("w1", "w2", "w3", "w4").forEach(w -> graph.follow(user(w + "-" + weather), weather));  // pulled
        fanout();
        long storm = post(weather, Audience.PUBLIC, "Storm warning");
        String late = user("late-" + weather);
        graph.follow(late, weather);
        assertThat(lanes.pending(Lanes.CHANGES)).isZero();                       // no backfill queued
        fanout();
        assertThat(stored(late)).isEmpty();
        assertThat(latest(late)).containsExactly(storm);
    }
}
