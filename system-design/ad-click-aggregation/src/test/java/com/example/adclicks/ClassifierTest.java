package com.example.adclicks;

import static com.example.adclicks.Clicks.at;
import static com.example.adclicks.Clicks.click;
import static com.example.adclicks.Clicks.invalid;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.adclicks.Click.Outcome;
import com.example.adclicks.Recount.Row;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ClassifierTest {
    private static final Click BILLED = click("c03", "i3", 5520931, "18:12:58");

    private static Seen billed(Click c) {
        return Seen.NONE.with(c, c);
    }

    @Test
    void resentCopyIsDroppedEvenIfItIsTheBilledClick() {
        assertThat(Classifier.decide(billed(BILLED), BILLED)).isEqualTo(Decision.DROP);
    }

    @Test
    void clickServerVerdictIsKept() {
        assertThat(Classifier.decide(Seen.NONE, invalid("c10", "i9", 5520931, "18:12:00", "bad_token")))
                .isEqualTo(Decision.KEEP_INVALID);
    }

    @Test
    void firstValidClickIsBilled() {
        assertThat(Classifier.decide(Seen.NONE, BILLED)).isEqualTo(Decision.BILL);
    }

    @Test
    void laterSecondClickIsADuplicate() {
        assertThat(Classifier.decide(billed(BILLED), click("c04", "i3", 5520931, "18:12:59")))
                .isEqualTo(Decision.DUPLICATE);
    }

    @Test
    void earlierClickArrivingLateSwaps() {
        assertThat(Classifier.decide(billed(BILLED), click("c02", "i3", 5520931, "18:12:40")))
                .isEqualTo(Decision.SWAP);
    }

    @Test
    void sameEventTimeIsDecidedByClickId() {
        assertThat(Classifier.decide(billed(BILLED), click("c00", "i3", 5520931, "18:12:58")))
                .isEqualTo(Decision.SWAP);
        assertThat(Classifier.decide(billed(BILLED), click("c99", "i3", 5520931, "18:12:58")))
                .isEqualTo(Decision.DUPLICATE);
    }

    @Test
    void swapBillsTheNewClickAndMovesTheOldOneToInvalid() {
        List<Click> out = new ArrayList<>();
        Click earlier = click("c02", "i3", 5520931, "18:11:40");
        Seen next = Classifier.classify(billed(BILLED), earlier, out::add);

        assertThat(out).extracting(Click::clickId, Click::outcome).containsExactly(
                org.assertj.core.groups.Tuple.tuple("c02", Outcome.BILLED),
                org.assertj.core.groups.Tuple.tuple("c03", Outcome.MOVED_TO_INVALID));
        assertThat(next.billed().clickId()).isEqualTo("c02");
        assertThat(next.has("c03")).isTrue();
    }

    /** Article 330's miniature archive below the cutoff (c08 arrived after it): the recount's minute rows. */
    @Test
    void recountOfArticle330ArchiveIgnoresArrivalOrder() {
        List<Click> archive = new ArrayList<>(List.of(
                click("c01", "i1", 5520931, "18:12:05"),
                click("c02", "i2", 5520931, "18:12:40"),
                click("c03", "i3", 5520931, "18:12:58"),
                click("c03", "i3", 5520931, "18:12:58"),     // resent copy
                click("c04", "i3", 5520931, "18:12:59"),     // double tap
                click("c05", "i4", 5520931, "18:13:10"),
                click("c09", "i8", 5520931, "18:12:20"),     // SDK beacon, 8 minutes late
                click("c06", "i5", 6100417, "18:12:30"),
                click("c07", "i6", 6100417, "18:13:20")));   // 3.5 hours late: the stream dropped it

        Map<Row, MinuteCounts> expected = Map.of(
                new Row(5520931, at("18:12:00"), "NP", "phone"), new MinuteCounts(4, 1, 720_000),
                new Row(5520931, at("18:13:00"), "NP", "phone"), new MinuteCounts(1, 0, 180_000),
                new Row(6100417, at("18:12:00"), "DE", "desktop"), new MinuteCounts(1, 0, 240_000),
                new Row(6100417, at("18:13:00"), "DE", "desktop"), new MinuteCounts(1, 0, 240_000));
        Random random = new Random(330);
        for (int i = 0; i < 20; i++) {
            Collections.shuffle(archive, random);
            assertThat(Recount.count(archive)).isEqualTo(expected);
        }
    }
}
