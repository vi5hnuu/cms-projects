package com.example.exchange;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The input log is the source of truth: replaying it reproduces every output and the book, byte for byte. */
class ReplayTest {

    @Test
    void sequencerNumbersWithoutGapsAndStampsFromItsClockOnly() {
        ReplicatedLog log = new ReplicatedLog();
        long[] now = {1_000};
        MatchingEngine engine = new MatchingEngine();
        Sequencer sequencer = new Sequencer(3, () -> now[0] += 7, log, engine);
        Fixtures.ARTICLE.subList(0, 7).forEach(sequencer::onInbound);

        List<SequencedMessage> entries = log.committed(ReplicatedLog.A);
        assertThat(entries).extracting(SequencedMessage::sequence).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L);
        assertThat(entries).extracting(SequencedMessage::timestampNanos).containsExactly(1007L, 1014L, 1021L, 1028L, 1035L, 1042L, 1049L);
        // Every output carries the time stamp of the input that caused it.
        List<Event> out = engine.takeEvents();
        assertThat(out).allSatisfy(e -> assertThat(e.time()).isEqualTo(entries.get((int) e.inputSeq() - 1).timestampNanos()));
        assertThat(out).extracting(Event::outSeq).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L);
    }

    @Test
    void replayingTheInputLogGivesIdenticalOutputsAndBook() {
        ReplicatedLog log = new ReplicatedLog();
        MatchingEngine live = new MatchingEngine();
        Sequencer sequencer = new Sequencer(3, Fixtures.clock(7), log, live);
        List<Event> sent = new ArrayList<>();
        for (InboundMessage m : Fixtures.randomFlow(42, 20_000, false)) {
            sequencer.onInbound(m);
            sent.addAll(live.takeEvents());
        }

        MatchingEngine restarted = new MatchingEngine();     // a restart, or a replica: same log, same engine
        List<Event> replayed = new ArrayList<>();
        for (SequencedMessage m : log.committed(ReplicatedLog.C)) {
            restarted.onMessage(m);
            replayed.addAll(restarted.takeEvents());
        }

        assertThat(sent).hasSizeGreaterThan(20_000);
        assertThat(sent).anyMatch(e -> e instanceof Event.Trade).anyMatch(e -> e instanceof Event.Killed)
                .anyMatch(e -> e instanceof Event.Replaced).anyMatch(e -> e instanceof Event.Rejected);
        assertThat(EventHash.of(replayed)).isEqualTo(EventHash.of(sent));
        assertThat(replayed).isEqualTo(sent);
        assertThat(restarted.book().levels(Side.BUY)).isEqualTo(live.book().levels(Side.BUY));
        assertThat(restarted.book().levels(Side.SELL)).isEqualTo(live.book().levels(Side.SELL));
    }

    @Test
    void arrivalOrderAloneDecidesWhoTrades() {
        List<InboundMessage> swapped = new ArrayList<>(Fixtures.ARTICLE);
        swapped.addFirst(swapped.remove(4));                 // MERI's sell at 41.28 arrives first
        List<Event> original = Fixtures.run(Fixtures.ARTICLE, 1), other = Fixtures.run(swapped, 1);

        assertThat(EventHash.of(other)).isNotEqualTo(EventHash.of(original));
        List<String> trades = Fixtures.lines(other).stream().filter(l -> l.startsWith("trade")).toList();
        // MERI's order is now order 1 and sits ahead of TIDE's at 41.28, so it sells first.
        assertThat(trades.subList(0, 2)).containsExactly(
                "trade 1: 100 @ 41.28  buy #7 LARK  sell #1 MERI",
                "trade 2: 300 @ 41.28  buy #7 LARK  sell #2 TIDE");
    }
}
