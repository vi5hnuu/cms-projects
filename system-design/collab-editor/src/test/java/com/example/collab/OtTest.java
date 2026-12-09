package com.example.collab;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.collab.Ot.Delete;
import com.example.collab.Ot.Edit;
import com.example.collab.Ot.Insert;
import java.util.Random;
import org.junit.jupiter.api.Test;

class OtTest {
    static final String BASE = "Request the new certificate two weeks before expiry";

    @Test
    void articleCasesConvergeWithTheSiteTieBreak() {
        // Different places: Lukas's insert at 28 becomes 32 on Priya's copy.
        assertBothOrders(new Insert(16, "TLS ", "priya"), new Insert(28, "at least ", "lukas"),
                "Request the new TLS certificate at least two weeks before expiry");
        // Same place: "lukas" sorts first, so OT gives "server TLS" where the CRDT gives "TLS server".
        assertBothOrders(new Insert(16, "TLS ", "priya"), new Insert(16, "server ", "lukas"),
                "Request the new server TLS certificate two weeks before expiry");
    }

    @Test
    void tp1HoldsForRandomPairs() {
        Random rnd = new Random(7);
        for (int i = 0; i < 20_000; i++) {
            String s = "abcdefgh".substring(rnd.nextInt(9));
            Edit a = random(rnd, s, "site-a"), b = random(rnd, s, "site-b");
            String viaA = Ot.apply(Ot.apply(s, a), Ot.transform(b, a));
            String viaB = Ot.apply(Ot.apply(s, b), Ot.transform(a, b));
            assertThat(viaA).as("%s on %s vs %s", s, a, b).isEqualTo(viaB);
        }
    }

    private static Edit random(Random rnd, String s, String site) {
        if (!s.isEmpty() && rnd.nextBoolean()) return new Delete(rnd.nextInt(s.length()));
        return new Insert(rnd.nextInt(s.length() + 1), "XY".substring(rnd.nextInt(2)), site);
    }

    private static void assertBothOrders(Edit priya, Edit lukas, String expected) {
        assertThat(Ot.apply(Ot.apply(BASE, priya), Ot.transform(lukas, priya))).isEqualTo(expected);
        assertThat(Ot.apply(Ot.apply(BASE, lukas), Ot.transform(priya, lukas))).isEqualTo(expected);
    }
}
