package com.example.feed;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Article 297's router: young posts to the fresh lane, backlog to the late lane, changes to their own lane. */
class LaneRouterTest {
    static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");
    final List<String> sent = new ArrayList<>();
    final Lanes lanes = new Lanes(null, null) {
        @Override
        void send(String lane, String key, PostEvent e) {
            sent.add(lane + " " + key + " " + e.postId());
        }
    };
    final LaneRouter router = new LaneRouter(lanes, new TestClock(NOW));

    static PostEvent event(PostEvent.Type type, Duration age) {
        return new PostEvent(type, 9001, "u-1001", Audience.PUBLIC, null, 1, NOW.minus(age));
    }

    @Test
    void newPostsAreFreshUpTo60SecondsOld() {
        router.route(event(PostEvent.Type.CREATED, Duration.ZERO));
        router.route(event(PostEvent.Type.CREATED, Duration.ofSeconds(60)));
        router.route(event(PostEvent.Type.CREATED, Duration.ofSeconds(61)));
        router.route(event(PostEvent.Type.CREATED, Duration.ofMinutes(10)));
        assertThat(sent).containsExactly("fanout-fresh u-1001 9001", "fanout-fresh u-1001 9001",
                "fanout-late u-1001 9001", "fanout-late u-1001 9001");
    }

    @Test
    void deletesAndAudienceChangesGoToTheChangesLaneWhateverTheirAge() {
        router.route(event(PostEvent.Type.DELETED, Duration.ZERO));
        router.route(event(PostEvent.Type.AUDIENCE_CHANGED, Duration.ofDays(2)));
        assertThat(sent).containsExactly("fanout-changes u-1001 9001", "fanout-changes u-1001 9001");
    }

    @Test
    void textEditsNeedNoFanout() {
        router.route(event(PostEvent.Type.TEXT_EDITED, Duration.ZERO));
        assertThat(sent).isEmpty();
    }
}
