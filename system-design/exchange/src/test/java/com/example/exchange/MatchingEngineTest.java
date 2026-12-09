package com.example.exchange;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.exchange.InboundMessage.NewOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Price-time priority, the time-in-force rules and the replace rule, checked against article 349's runnable. */
class MatchingEngineTest {

    @Test
    void articleScenarioGivesTheSameOutputsAsThePythonEngine() throws Exception {
        List<String> lines = Fixtures.lines(Fixtures.run(Fixtures.ARTICLE, 1));
        assertThat(lines).isEqualTo(Fixtures.ARTICLE_LINES);

        // The article prints sha256("\n".join(lines))[:12] for this run; same text, same digest.
        byte[] sha = MessageDigest.getInstance("SHA-256").digest(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
        assertThat(HexFormat.of().formatHex(sha).substring(0, 12)).isEqualTo("d43a79f41209");
    }

    @Test
    void articleScenarioLeavesTheBookTheArticlePrints() {
        MatchingEngine engine = new MatchingEngine();
        Sequencer sequencer = new Sequencer(3, Fixtures.clock(1), new ReplicatedLog(), engine);
        Fixtures.ARTICLE.forEach(sequencer::onInbound);
        assertThat(engine.book().levels(Side.SELL)).containsExactly(new OrderBook.Level(4131, 400, List.of(12L)));
        assertThat(engine.book().levels(Side.BUY)).containsExactly(new OrderBook.Level(4125, 300, List.of(2L)));
    }

    @Test
    void tryItDayOrderEmptiesTheBidsThenTheFillOrKillFills() {
        List<InboundMessage> msgs = new ArrayList<>(Fixtures.ARTICLE);
        msgs.set(10, new NewOrder("NGPF", Side.SELL, 1200, 4100, TimeInForce.DAY));
        List<String> lines = Fixtures.lines(Fixtures.run(msgs, 1));
        assertThat(lines).containsSubsequence(
                "trade 4: 50 @ 41.29  buy #7 LARK  sell #9 NGPF",
                "trade 5: 150 @ 41.26  buy #4 LARK  sell #9 NGPF",
                "trade 6: 200 @ 41.25  buy #8 MERI  sell #9 NGPF",
                "trade 7: 600 @ 41.25  buy #2 TIDE  sell #9 NGPF",
                "order 9 rests: 200 @ 41.00",
                "trade 8: 200 @ 41.00  buy #10 LARK  sell #9 NGPF",
                "trade 9: 100 @ 41.30  buy #10 LARK  sell #3 NGPF");
        assertThat(lines).noneMatch(l -> l.contains("killed"));
    }
}
