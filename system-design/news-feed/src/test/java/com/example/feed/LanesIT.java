package com.example.feed;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Article 297's lanes: after an outage the backlog goes to the late lane and fresh posts go first. */
class LanesIT extends IntegrationTest {

    @Test
    void afterAnOutageFreshPostsAreFannedOutBeforeTheBacklog() {
        Cast c = cast();
        long beforeOutage = post(c.mira(), Audience.FRIENDS, "Posted just before the outage");
        clock.advance(Duration.ofMinutes(10));                       // relay and workers down for 10 minutes
        long afterRecovery = post(c.mira(), Audience.FRIENDS, "Posted after recovery");

        relay.runOnce();
        assertThat(lanes.pending(Lanes.LATE)).isEqualTo(1);
        assertThat(lanes.pending(Lanes.FRESH)).isEqualTo(1);

        worker.runOnce();                                            // one task: the fresh one, though queued later
        assertThat(stored(c.tomas())).containsExactly(afterRecovery);
        worker.runOnce();
        assertThat(stored(c.tomas())).containsExactly(afterRecovery, beforeOutage);
        assertThat(worker.runOnce()).isFalse();
    }

    @Test
    void cleanupWaitsBehindNewPosts() {
        Cast c = cast();
        long old = post(c.mira(), Audience.FRIENDS, "Old news");
        fanout();
        posts.delete(c.mira(), old);
        long fresh = post(c.mira(), Audience.FRIENDS, "Fresh news");
        relay.runOnce();

        worker.runOnce();                                            // the delete was routed first, runs second
        assertThat(stored(c.jun())).containsExactly(fresh, old);
        worker.runOnce();
        assertThat(stored(c.jun())).containsExactly(fresh);
    }
}
