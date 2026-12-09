package com.example.feed;

import java.time.Clock;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Sorts post events into lanes (article 297). A new post younger than FRESH_FOR goes to the fresh lane;
 * an older one is backlog (the fan-out was down or far behind) and goes to the late lane, so it never
 * delays posts written after recovery.
 */
@Component
class LaneRouter {
    static final Duration FRESH_FOR = Duration.ofSeconds(60);

    private final Lanes lanes;
    private final Clock clock;

    LaneRouter(Lanes lanes, Clock clock) {
        this.lanes = lanes;
        this.clock = clock;
    }

    /** Called by OutboxRelay for each event (a @KafkaListener on post-events in production). */
    void route(PostEvent e) {
        String lane = switch (e.type()) {
            case CREATED -> e.age(clock).compareTo(FRESH_FOR) <= 0 ? "fanout-fresh" : "fanout-late";
            case DELETED, AUDIENCE_CHANGED -> "fanout-changes";
            case TEXT_EDITED -> null;                         // feeds hold IDs: nothing to do
        };
        if (lane != null) lanes.send(lane, e.authorId(), e);  // keyed by author
    }
}
