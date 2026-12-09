package com.example.collab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CrdtDocTest {
    static final String BASE = "Request the new certificate two weeks before expiry";
    static final JsonMapper JSON = JsonMapper.builder().build();

    /** Two copies that both hold BASE, typed by "base" as one run: IDs (1, base) to (51, base). */
    static CrdtDoc[] twoCopies() {
        CrdtDoc a = new CrdtDoc(), b = new CrdtDoc();
        CrdtUpdate base = a.localInsert(0, BASE, "base");
        b.integrate(base);
        return new CrdtDoc[] {a, b};
    }

    @Test
    void sameSpotConcurrentInsertsConvergeWithWordsWhole() {
        // The runnable in article 353: both type after "the new " at the same moment.
        CrdtDoc[] c = twoCopies();
        CrdtUpdate fromPriya = c[0].localInsert(16, "TLS ", "priya");
        CrdtUpdate fromLukas = c[1].localInsert(16, "server ", "lukas");
        assertThat(((Op.Insert) fromPriya.ops().getFirst()).id()).isEqualTo(new CharId(52, "priya"));
        assertThat(((Op.Insert) fromLukas.ops().getFirst()).id()).isEqualTo(new CharId(52, "lukas"));
        c[0].integrate(fromLukas);
        c[1].integrate(fromPriya);
        // Equal counters: the larger client ID, "priya", goes first.
        assertThat(c[0].text()).isEqualTo("Request the new TLS server certificate two weeks before expiry");
        assertThat(c[1].text()).isEqualTo(c[0].text());
    }

    @Test
    void differentPlacesKeepBothEditsWhereTheyWereTyped() {
        CrdtDoc[] c = twoCopies();
        CrdtUpdate fromPriya = c[0].localInsert(16, "TLS ", "priya");
        CrdtUpdate fromLukas = c[1].localInsert(28, "at least ", "lukas");
        c[0].integrate(fromLukas);
        c[1].integrate(fromPriya);
        assertThat(c[0].text()).isEqualTo("Request the new TLS certificate at least two weeks before expiry");
        assertThat(c[1].text()).isEqualTo(c[0].text());
    }

    @Test
    void localEditsBehaveLikeStringEdits() {
        Random rnd = new Random(42);
        CrdtDoc doc = new CrdtDoc();
        StringBuilder expected = new StringBuilder();
        for (int i = 0; i < 2_000; i++) {
            if (expected.length() > 0 && rnd.nextInt(3) == 0) {
                int at = rnd.nextInt(expected.length());
                int n = 1 + rnd.nextInt(Math.min(3, expected.length() - at));
                doc.localDelete(at, n);
                expected.delete(at, at + n);
            } else {
                int at = rnd.nextInt(expected.length() + 1);
                String s = "xyz".substring(rnd.nextInt(3));
                doc.localInsert(at, s, "me");
                expected.insert(at, s);
            }
            assertThat(doc.text()).isEqualTo(expected.toString());
        }
    }

    @Test
    void integratingTwiceChangesNothing() {
        CrdtDoc[] c = twoCopies();
        CrdtUpdate ins = c[0].localInsert(8, "old ", "priya");
        CrdtUpdate del = c[0].localDelete(0, 8);
        for (int i = 0; i < 2; i++) {
            c[1].integrate(ins);
            c[1].integrate(del);
        }
        assertThat(c[1].text()).isEqualTo(c[0].text()).isEqualTo("old the new certificate two weeks before expiry");
    }

    @Test
    void validateAcceptsOnlyThisConnectionsClientIdsAndKnownCharacters() {
        CrdtDoc[] c = twoCopies();
        CrdtDoc server = c[1];
        CrdtUpdate fromLukas = c[0].localInsert(16, "server ", "lukas");
        Set<String> lukasIds = Set.of("lukas");

        assertThat(server.validate(fromLukas.toJson(), lukasIds)).isEqualTo(fromLukas);
        // The same update from a connection that registered only "priya": characters under a foreign ID.
        assertThatThrownBy(() -> server.validate(fromLukas.toJson(), Set.of("priya")))
                .isInstanceOf(InvalidUpdateException.class).hasMessageContaining("not this connection's");
        // Points at a character nobody has.
        assertThatThrownBy(() -> server.validate(insert(100, "lukas", 99, "nobody"), lukasIds))
                .hasMessageContaining("unknown character");
        // A counter not above the character it follows breaks the merge rule.
        assertThatThrownBy(() -> server.validate(insert(10, "lukas", 16, "base"), lukasIds))
                .hasMessageContaining("counter");
        // Deleting a character nobody has.
        assertThatThrownBy(() -> server.validate(JSON.readTree("{\"ops\":[{\"delete\":[[999,\"base\"]]}]}"), lukasIds))
                .hasMessageContaining("unknown character");
        // Not an update at all.
        assertThatThrownBy(() -> server.validate(JSON.readTree("{\"ops\":[]}"), lukasIds))
                .isInstanceOf(InvalidUpdateException.class);
        assertThat(server.text()).isEqualTo(BASE);   // validate never changes the copy
    }

    @Test
    void snapshotEncodingKeepsTombstones() {
        CrdtDoc[] c = twoCopies();
        c[0].localDelete(8, 4);
        CrdtDoc copy = CrdtDoc.decode(c[0].encode());
        assertThat(copy.text()).isEqualTo("Request new certificate two weeks before expiry");
        // A late insert pointing at a deleted character still lands in the same place on both.
        CrdtUpdate late = c[1].localInsert(11, "X", "lukas");      // typed right after "the" on a copy that still has it
        copy.integrate(late);
        c[0].integrate(late);
        assertThat(copy.text()).isEqualTo(c[0].text()).isEqualTo("Request Xnew certificate two weeks before expiry");
    }

    private static tools.jackson.databind.JsonNode insert(long counter, String client, long afterCounter, String afterClient) {
        return new CrdtUpdate(java.util.List.of(new Op.Insert(new CharId(counter, client),
                new CharId(afterCounter, afterClient), "x"))).toJson();
    }
}
