package com.example.collab;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Property: copies that make random concurrent edits and receive each other's updates in random orders
 * all end with the same text, and so does a server copy that integrates every update in one log order.
 * 500 seeded histories; a failure prints the seed to reproduce.
 */
class CrdtConvergenceTest {
    private static final Set<String> ALL = Set.of("a", "b", "c");

    private static final class Copy {
        final String client;
        final CrdtDoc doc = new CrdtDoc();
        final List<CrdtUpdate> inbox = new ArrayList<>();   // arrived, in no particular order

        Copy(String client) { this.client = client; }

        /** Integrates a random update from the inbox whose characters it already knows; false if none. */
        boolean deliverOne(Random rnd) {
            int start = inbox.isEmpty() ? 0 : rnd.nextInt(inbox.size());
            for (int k = 0; k < inbox.size(); k++) {
                int i = (start + k) % inbox.size();
                if (ready(inbox.get(i))) {
                    doc.integrate(inbox.remove(i));
                    return true;
                }
            }
            return false;
        }

        private boolean ready(CrdtUpdate u) {
            try {
                doc.validate(u.toJson(), ALL);   // throws while a referenced character hasn't arrived
                return true;
            } catch (InvalidUpdateException e) {
                return false;
            }
        }
    }

    @Test
    void randomConcurrentHistoriesConverge() {
        for (long seed = 1; seed <= 500; seed++) {
            Random rnd = new Random(seed);
            List<Copy> copies = List.of(new Copy("a"), new Copy("b"), new Copy("c"));
            CrdtDoc server = new CrdtDoc();                       // integrates in creation order: one log
            for (int step = 0; step < 40; step++) {
                Copy c = copies.get(rnd.nextInt(3));
                if (rnd.nextInt(3) == 0) {
                    c.deliverOne(rnd);                            // something arrives, maybe late
                    continue;
                }
                String text = c.doc.text();
                CrdtUpdate u;
                if (!text.isEmpty() && rnd.nextInt(3) == 0) {
                    int at = rnd.nextInt(text.length());
                    u = c.doc.localDelete(at, 1 + rnd.nextInt(Math.min(2, text.length() - at)));
                } else {
                    u = c.doc.localInsert(rnd.nextInt(text.length() + 1), c.client.repeat(1 + rnd.nextInt(3)), c.client);
                }
                server.integrate(u);
                for (Copy other : copies) if (other != c) other.inbox.add(u);
            }
            for (Copy c : copies) while (!c.inbox.isEmpty()) assertThat(c.deliverOne(rnd)).as("seed " + seed).isTrue();
            for (Copy c : copies) assertThat(c.doc.text()).as("seed " + seed).isEqualTo(server.text());
        }
    }
}
