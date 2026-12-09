package com.example.exchange;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Article 351, deep dive 6: the leader holds outputs until their input is on 2 of 3 nodes, outputs carry
 * the term, and a standby that applied the same inputs takes over with no gap and no duplicate.
 */
class FailoverTest {
    private final List<Thread> threads = new ArrayList<>();
    private final List<EngineLoop> loops = new ArrayList<>();

    private EngineLoop start(EngineLoop loop) {
        Thread t = Thread.ofPlatform().name("engine-term").daemon().start(loop);
        loops.add(loop);
        threads.add(t);
        return loop;
    }

    @AfterEach
    void stopLoops() throws InterruptedException {
        loops.forEach(EngineLoop::stop);
        for (Thread t : threads) t.join(5_000);
    }

    @Test
    void outputsWaitUntilTheirInputIsOnTwoOfThreeNodes() {
        ReplicatedLog log = new ReplicatedLog();
        Outputs outputs = new Outputs();
        OutputReader gateway = new OutputReader();
        outputs.subscribe(gateway);
        EngineLoop leader = start(new EngineLoop(new MatchingEngine(), log, outputs, new Role(1), List.of()));
        Sequencer sequencer = new Sequencer(3, Fixtures.clock(1), log, leader);

        log.setUp(ReplicatedLog.B, false);                   // only the leader's own copy: nothing is committed
        log.setUp(ReplicatedLog.C, false);
        Fixtures.ARTICLE.subList(0, 7).forEach(sequencer::onInbound);
        await().atMost(Duration.ofSeconds(5)).until(() -> leader.lastApplied() == 7);
        assertThat(log.commitIndex()).isZero();
        assertThat(gateway.received()).isEmpty();             // matched, but held: no ack, no execution

        log.setUp(ReplicatedLog.B, true);                    // the standby catches up: 2 of 3 copies
        await().atMost(Duration.ofSeconds(5)).until(() -> gateway.received().size() == 10);
        assertThat(Fixtures.lines(gateway.received())).isEqualTo(Fixtures.ARTICLE_LINES.subList(0, 10));
    }

    @Test
    void leaderDiesMidInputStandbyTakesOverWithNoGapAndNoDuplicate() throws InterruptedException {
        List<InboundMessage> flow = Fixtures.randomFlow(351, 5_000, true);
        // Find an input at or after 3,000 that produced at least 3 outputs; the leader dies after sending its first.
        List<Event> dry = Fixtures.run(flow, 9);
        long crashInput = dry.stream().filter(e -> e.inputSeq() >= 3_000)
                .filter(e -> dry.stream().filter(x -> x.inputSeq() == e.inputSeq()).count() >= 3)
                .findFirst().orElseThrow().inputSeq();
        long crashAfterOut = dry.stream().filter(e -> e.inputSeq() == crashInput).findFirst().orElseThrow().outSeq();

        ReplicatedLog log = new ReplicatedLog();
        Outputs network = new Outputs();
        OutputReader gateway = new OutputReader();
        network.subscribe(gateway);
        AtomicBoolean aDead = new AtomicBoolean();
        Outputs fromA = new Outputs() {                      // node A's network card: silent once A is dead
            @Override
            public void publish(Event e, long term) {
                if (aDead.get()) return;
                network.publish(e, term);
                if (e.outSeq() == crashAfterOut) aDead.set(true);
            }
        };
        UtcClock clock = Fixtures.clock(9);
        EngineLoop leaderA = start(new EngineLoop(new MatchingEngine(), log, fromA, new Role(7), List.of()));
        Sequencer sequencerA = new Sequencer(3, clock, log, leaderA);
        flow.subList(0, (int) crashInput).forEach(sequencerA::onInbound);
        await().atMost(Duration.ofSeconds(10)).untilTrue(aDead);
        leaderA.stop();
        log.setUp(ReplicatedLog.A, false);

        List<Event> sent = gateway.received();
        assertThat(sent).hasSize((int) crashAfterOut);
        assertThat(sent.getLast().inputSeq()).isEqualTo(crashInput);

        // B: already applied every committed input; it agrees with all that was sent, so it leads term 8.
        Standby standby = new Standby();
        standby.apply(log.committed(ReplicatedLog.B));
        assertThat(standby.agreesWith(sent)).isTrue();
        EngineLoop leaderB = start(standby.promote(log, network, 8, sent));
        Sequencer sequencerB = new Sequencer(3, clock, log, leaderB);
        assertThat(sequencerB.lastSequence()).isEqualTo(crashInput);
        flow.subList((int) crashInput, flow.size()).forEach(sequencerB::onInbound);

        // A run in which nothing failed: the whole log through one engine.
        MatchingEngine reference = new MatchingEngine();
        List<Event> expected = new ArrayList<>();
        for (SequencedMessage m : log.committed(ReplicatedLog.C)) {
            reference.onMessage(m);
            expected.addAll(reference.takeEvents());
        }
        await().atMost(Duration.ofSeconds(10)).until(() -> gateway.received().size() == expected.size());
        assertThat(gateway.received()).isEqualTo(expected);
        assertThat(gateway.gaps()).isZero();
        assertThat(gateway.duplicates()).isZero();

        // A wakes up after its pause and sends what it still held, under term 7: fenced.
        network.publish(expected.get((int) crashAfterOut), 7);
        assertThat(gateway.staleDropped()).isEqualTo(1);
        assertThat(gateway.received()).isEqualTo(expected);
    }

    @Test
    void standbyThatStampsTimesFromItsOwnClockIsNotPromoted() {
        ReplicatedLog log = new ReplicatedLog();
        MatchingEngine leader = new MatchingEngine();
        Sequencer sequencer = new Sequencer(3, Fixtures.clock(5), log, leader);
        Fixtures.randomFlow(351, 1_000, true).forEach(sequencer::onInbound);
        List<Event> sent = leader.takeEvents();

        Standby faithful = new Standby();
        faithful.apply(log.committed(ReplicatedLog.B));
        assertThat(faithful.agreesWith(sent)).isTrue();

        Standby ownClock = new Standby();                     // re-stamps each input: a clock read not in the log
        long[] skew = {0};
        ownClock.apply(log.committed(ReplicatedLog.B).stream()
                .map(m -> new SequencedMessage(m.partition(), m.sequence(), m.timestampNanos() + (skew[0] += 3) * 1_000, m.body()))
                .toList());
        assertThat(ownClock.agreesWith(sent)).isFalse();
        assertThatThrownBy(() -> ownClock.promote(log, new Outputs(), 8, sent))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("not promoted");
    }
}
