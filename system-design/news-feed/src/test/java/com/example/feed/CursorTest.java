package com.example.feed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Opaque cursors and feed-entry members survive a round trip; anything else is rejected. */
class CursorTest {
    @Test
    void rankedCursorIsSessionPlusPosition() {
        Cursor c = Cursor.decode(Cursor.ranked("s7f3", 20).encode());
        assertThat(c.isRanked()).isTrue();
        assertThat(c.session()).isEqualTo("s7f3");
        assertThat(c.position()).isEqualTo(20);
    }

    @Test
    void latestCursorIsTheLastPostId() {
        Cursor c = Cursor.decode(Cursor.latest(7398001163954176L).encode());
        assertThat(c.isRanked()).isFalse();
        assertThat(c.before()).isEqualTo(7398001163954176L);
    }

    @Test
    void cursorsAreOpaqueAndUrlSafe() {
        assertThat(Cursor.ranked("s7f3", 40).encode()).matches("[A-Za-z0-9_-]+");
    }

    @Test
    void handBuiltOrDamagedCursorsAreRejected() {
        for (String bad : new String[] {"not base64!", "eA", Cursor.ranked("s7f3", 20).encode() + "x", "cjpzN2YzOi0x"}) {
            assertThatThrownBy(() -> Cursor.decode(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void feedEntryMemberRoundTrip() {
        FeedEntry e = new FeedEntry(9002, "u-1001", Via.FRIEND, 2);
        assertThat(e.member()).isEqualTo("9002|u-1001|FRIEND|2");
        assertThat(FeedEntry.parse(e.member())).isEqualTo(e);
    }
}
