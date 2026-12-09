package com.example.feed;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The visibility matrix of article 295, row by row, from each viewer's own graph. */
class AudienceRuleTest {
    static final String MIRA = "u-1001", TOMAS = "u-1002", JUN = "u-1003", OLA = "u-1004", REN = "u-1005";
    final AudienceRule rule = new AudienceRule();

    static PostMeta post(long id, Audience audience, Long list, int version, boolean deleted) {
        return new PostMeta(id, MIRA, audience, list, version, deleted, Instant.EPOCH);
    }

    static final List<PostMeta> POSTS = List.of(
            post(9001, Audience.PUBLIC, null, 1, false),
            post(9002, Audience.FRIENDS, null, 1, false),
            post(9003, Audience.LIST, 1L, 1, false),
            post(9004, Audience.ONLY_ME, null, 1, false),
            post(9005, Audience.FRIENDS, null, 1, true));

    static ViewerGraph graphOf(String viewer) {
        return switch (viewer) {
            case MIRA -> new ViewerGraph(MIRA, Set.of(TOMAS, JUN, REN), Set.of(), Set.of(REN), Set.of(), Set.of());
            case TOMAS -> new ViewerGraph(TOMAS, Set.of(MIRA), Set.of(), Set.of(), Set.of(), Set.of(1L));
            case JUN -> new ViewerGraph(JUN, Set.of(MIRA), Set.of(), Set.of(), Set.of(), Set.of());
            case OLA -> new ViewerGraph(OLA, Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
            case REN -> new ViewerGraph(REN, Set.of(MIRA), Set.of(), Set.of(MIRA), Set.of(), Set.of());
            default -> throw new IllegalArgumentException(viewer);
        };
    }

    List<Boolean> column(String viewer, ViewerGraph g) {
        return POSTS.stream().map(p -> rule.allows(viewer, p, g)).toList();
    }

    @Test
    void matrixOfArticle295() {
        assertThat(column(MIRA, graphOf(MIRA))).containsExactly(true, true, true, true, false);
        assertThat(column(TOMAS, graphOf(TOMAS))).containsExactly(true, true, true, false, false);
        assertThat(column(JUN, graphOf(JUN))).containsExactly(true, true, false, false, false);
        assertThat(column(OLA, graphOf(OLA))).containsExactly(true, false, false, false, false);
        assertThat(column(REN, graphOf(REN))).containsExactly(false, false, false, false, false);
    }

    @Test
    void narrowingPost9002ToTheListHidesItFromJun() {
        PostMeta narrowed = post(9002, Audience.LIST, 1L, 2, false);
        assertThat(rule.allows(JUN, narrowed, graphOf(JUN))).isFalse();
        assertThat(rule.allows(TOMAS, narrowed, graphOf(TOMAS))).isTrue();
    }

    @Test
    void aBlockByTheViewerWorksBothWays() {
        ViewerGraph olaBlockedMira = new ViewerGraph(OLA, Set.of(), Set.of(), Set.of(MIRA), Set.of(), Set.of());
        assertThat(column(OLA, olaBlockedMira)).containsOnly(false);
    }
}
