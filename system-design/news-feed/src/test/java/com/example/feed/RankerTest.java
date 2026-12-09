package com.example.feed;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The stand-in ranker: same input, same order; newer and closer first; no author twice in a row. */
class RankerTest {
    static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");
    final Ranker ranker = new Ranker();

    @Test
    void sameInputSameOrder() {
        List<FeedEntry> cands = new java.util.ArrayList<>();
        Map<Long, Instant> created = new HashMap<>();
        for (int i = 0; i < 300; i++) {
            Via via = Via.values()[i % 3];
            cands.add(new FeedEntry(1000 + i, "a" + (i % 7), via, 1));
            created.put(1000L + i, NOW.minus(Duration.ofMinutes((i * 37L) % 4000)));
        }
        List<FeedEntry> once = ranker.rank(cands, created, NOW);
        assertThat(ranker.rank(cands.reversed(), created, NOW)).isEqualTo(once);
        assertThat(once).hasSize(300).doesNotHaveDuplicates();
    }

    @Test
    void aFriendsPostBeatsAPagePostOfTheSameAgeAndNewerBeatsOlder() {
        FeedEntry page = new FeedEntry(1, "p", Via.PAGE, 1), friend = new FeedEntry(2, "f", Via.FRIEND, 1);
        FeedEntry oldFriend = new FeedEntry(3, "g", Via.FRIEND, 1);
        Map<Long, Instant> created = Map.of(1L, NOW, 2L, NOW, 3L, NOW.minus(Duration.ofDays(2)));
        assertThat(ranker.rank(List.of(page, oldFriend, friend), created, NOW)).containsExactly(friend, page, oldFriend);
    }

    @Test
    void diversityKeepsOneAuthorFromFillingThePage() {
        List<FeedEntry> ranked = List.of(e(1, "a"), e(2, "a"), e(3, "a"), e(4, "b"), e(5, "c"));
        assertThat(Ranker.diversify(ranked).stream().map(FeedEntry::authorId).toList())
                .containsExactly("a", "b", "a", "c", "a");      // the last two can't be helped
    }

    static FeedEntry e(long id, String author) {
        return new FeedEntry(id, author, Via.FRIEND, 1);
    }
}
