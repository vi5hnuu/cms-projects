package com.example.collab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The session server's rules, with in-process editors and a real PostgreSQL. snapshot-every is 5 here. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "collab.snapshot-every=5")
@Import(Postgres.class)
class DocumentSessionIT {
    @Autowired Sessions server;
    @Autowired UpdateLog log;
    @Autowired Members members;
    @Autowired JdbcClient jdbc;

    @Test
    void aViewersUpdateIsRejectedAndNeverRelayed() throws Exception {
        String d = Docs.create(jdbc, "priya:editor", "wen:viewer");
        TestEditor priya = TestEditor.join(server, d, "priya", Docs.clientId("priya"), 0);
        priya.next("joined");
        TestEditor wen = TestEditor.join(server, d, "wen", Docs.clientId("wen"), 0);
        assertThat(wen.next("joined").path("role").asString()).isEqualTo("viewer");

        wen.type("w-1", 0, "hello");
        assertThat(wen.next("reject").path("code").asString()).isEqualTo("read_only");

        priya.type("p-1", 0, "Rotate");
        assertThat(priya.next("ack").path("seq").asLong()).isEqualTo(1);
        assertThat(wen.next("update").path("cid").asString()).isEqualTo("p-1");   // the first thing wen gets
        assertThat(priya.drain()).isEmpty();
        assertThat(Docs.rows(jdbc, d)).isEqualTo(1);
    }

    @Test
    void charactersOnlyUnderYourOwnClientId() throws Exception {
        String d = Docs.create(jdbc, "priya:editor", "lukas:editor");
        String priyaId = Docs.clientId("priya");
        TestEditor priya = TestEditor.join(server, d, "priya", priyaId, 0);
        priya.next("joined");

        // Lukas's app reuses Priya's client ID: refused while Priya is connected, and after she leaves.
        TestEditor reused = TestEditor.join(server, d, "lukas", priyaId, 0);
        assertThat(reused.next("reject").path("code").asString()).isEqualTo("client_id_taken");
        priya.leave();
        TestEditor reusedLater = TestEditor.join(server, d, "lukas", priyaId, 0);
        assertThat(reusedLater.next("reject").path("code").asString()).isEqualTo("client_id_taken");

        // With an ID of its own, Lukas still can't send characters under Priya's.
        TestEditor lukas = TestEditor.join(server, d, "lukas", Docs.clientId("lukas"), 0);
        lukas.next("joined");
        lukas.send("l-1", new CrdtUpdate(List.of(new Op.Insert(new CharId(1, priyaId), null, "x"))));
        assertThat(lukas.next("reject").path("code").asString()).isEqualTo("bad_update");
        assertThat(Docs.rows(jdbc, d)).isZero();
    }

    @Test
    void aResendAfterALostAckGetsTheOriginalSeqAndIsNotRelayedAgain() throws Exception {
        String d = Docs.create(jdbc, "priya:editor", "wen:viewer");
        TestEditor wen = TestEditor.join(server, d, "wen", Docs.clientId("wen"), 0);
        wen.next("joined");
        TestEditor priya = TestEditor.join(server, d, "priya", Docs.clientId("priya"), 0);
        priya.next("joined");
        CrdtUpdate p1 = priya.type("p-1", 0, "Rotate");
        priya.next("ack");
        assertThat(wen.next("update").path("seq").asLong()).isEqualTo(1);

        // The ack was lost on the way: Priya reconnects and resends p-1 from the outbox.
        priya.leave();
        TestEditor again = priya.rejoin(server, 1);
        again.next("joined");
        again.send("p-1", p1);
        assertThat(again.next("ack").path("seq").asLong()).isEqualTo(1);

        // The same update sent twice in a row (usually both land in one batch).
        CrdtUpdate p2 = again.copy.localInsert(6, " TLS", again.clientId);
        again.send("p-2", p2);
        again.send("p-2", p2);
        assertThat(again.next("ack").path("seq").asLong()).isEqualTo(2);
        assertThat(again.next("ack").path("seq").asLong()).isEqualTo(2);

        assertThat(wen.next("update").path("seq").asLong()).isEqualTo(2);
        assertThat(wen.drain()).isEmpty();                                 // p-1 and p-2 arrived once each
        assertThat(wen.copy.text()).isEqualTo("Rotate TLS");
        assertThat(Docs.rows(jdbc, d)).isEqualTo(2);
    }

    @Test
    void aStaleOwnerIsFencedAndTheClientResendsToTheNewOwner() throws Exception {
        String d = Docs.create(jdbc, "priya:editor", "lukas:editor");
        TestEditor priya = TestEditor.join(server, d, "priya", Docs.clientId("priya"), 0);
        priya.next("joined");
        priya.type("p-1", 0, "Rotate");
        priya.next("ack");

        // A second session server opens the same document (the directory failed over, say): epoch 1 -> 2.
        Sessions serverB = new Sessions(log, members, 5, 5);
        TestEditor lukas = TestEditor.join(serverB, d, "lukas", Docs.clientId("lukas"), 0);
        lukas.next("joined");
        assertThat(lukas.copy.text()).isEqualTo("Rotate");                // B loaded what A had stored

        // The old owner still believes it owns the document; its next append matches no row.
        CrdtUpdate p2 = priya.type("p-2", 6, " certificates");
        await().until(() -> priya.closedReason != null);
        assertThat(priya.closedReason).isEqualTo("owner changed");
        assertThat(priya.drain()).isEmpty();                               // never acked
        assertThat(Docs.rows(jdbc, d)).isEqualTo(1);

        // Priya's client reconnects, now to B, and resends its outbox.
        TestEditor priyaB = priya.rejoin(serverB, 1);
        priyaB.next("joined");
        priyaB.send("p-2", p2);
        assertThat(priyaB.next("ack").path("seq").asLong()).isEqualTo(2);
        lukas.next("update");
        assertThat(lukas.copy.text()).isEqualTo(priyaB.copy.text()).isEqualTo("Rotate certificates");
        assertThat(jdbc.sql("SELECT epoch FROM doc_updates WHERE doc_id = ? ORDER BY seq").param(d)
                .query(Long.class).list()).containsExactly(1L, 2L);
    }

    @Test
    void offlineEditsAreRejectedAfterADemotion() throws Exception {
        String d = Docs.create(jdbc, "priya:editor", "lukas:editor");
        TestEditor lukas = TestEditor.join(server, d, "lukas", Docs.clientId("lukas"), 0);
        lukas.next("joined");
        lukas.type("l-1", 0, "Rotate certificates");
        assertThat(lukas.next("ack").path("seq").asLong()).isEqualTo(1);
        lukas.leave();                                                      // the train leaves the station

        TestEditor priya = TestEditor.join(server, d, "priya", Docs.clientId("priya"), 0);
        priya.next("joined");
        priya.type("p-1", 0, "Runbook: ");
        priya.next("ack");
        // Offline, Lukas keeps typing into the local copy; meanwhile Lukas is made a commenter.
        CrdtUpdate l2 = lukas.copy.localInsert(lukas.copy.text().length(), " every 90 days", lukas.clientId);
        jdbc.sql("UPDATE doc_members SET role = 'commenter' WHERE doc_id = ? AND user_id = 'lukas'").param(d).update();

        TestEditor back = lukas.rejoin(server, 1);
        var joined = back.next("joined");
        assertThat(joined.path("role").asString()).isEqualTo("commenter");
        assertThat(joined.get("updates").size()).isEqualTo(1);              // caught up with seq 2
        back.send("l-2", l2);
        assertThat(back.next("reject").path("code").asString()).isEqualTo("read_only");

        assertThat(priya.drain()).isEmpty();                                // nobody else ever has l-2
        assertThat(Docs.rows(jdbc, d)).isEqualTo(2);
        assertThat(log.load(d).orElseThrow().doc().text()).isEqualTo("Runbook: Rotate certificates");
    }

    @Test
    void snapshotsEveryNAndOnLastLeaveSoAnOpenReplaysOnlyTheTail() throws Exception {
        String d = Docs.create(jdbc, "priya:editor");
        TestEditor priya = TestEditor.join(server, d, "priya", Docs.clientId("priya"), 0);
        priya.next("joined");
        for (int i = 1; i <= 7; i++) {
            priya.type("p-" + i, priya.copy.text().length(), i + " ");
            assertThat(priya.next("ack").path("seq").asLong()).isEqualTo(i);
        }
        assertThat(snapshots(d)).containsExactly(5L);                       // every 5 updates
        priya.leave();
        await().until(() -> snapshots(d).contains(7L));                     // and when the last one leaves

        UpdateLog.Loaded open = log.load(d).orElseThrow();
        assertThat(open.replayed()).isZero();
        assertThat(open.doc().text()).isEqualTo("1 2 3 4 5 6 7 ");

        // A crash leaves a tail: two more updates, then a new owner opens from snapshot 7 plus 8 and 9.
        TestEditor again = priya.rejoin(server, 7);
        again.next("joined");
        again.type("p-8", again.copy.text().length(), "8 ");
        again.next("ack");
        again.type("p-9", again.copy.text().length(), "9 ");
        again.next("ack");
        TestEditor reader = TestEditor.join(new Sessions(log, members, 5, 5), d, "priya", Docs.clientId("priya"), 0);
        assertThat(reader.next("joined").path("seq").asLong()).isEqualTo(9);
        assertThat(reader.copy.text()).isEqualTo("1 2 3 4 5 6 7 8 9 ");
        open = log.load(d).orElseThrow();
        assertThat(open.snapshotSeq()).isEqualTo(7);
        assertThat(open.replayed()).isEqualTo(2);
    }

    @Test
    void aFailedAppendDropsTheSessionSoNobodySeesUnstoredEdits() throws Exception {
        String d = Docs.create(jdbc, "priya:editor", "wen:viewer");
        TestEditor wen = TestEditor.join(server, d, "wen", Docs.clientId("wen"), 0);
        wen.next("joined");
        TestEditor priya = TestEditor.join(server, d, "priya", Docs.clientId("priya"), 0);
        priya.next("joined");
        priya.type("p-1", 0, "Rotate");
        priya.next("ack");
        wen.next("update");

        // A database error (not an epoch fence): this document's second row violates a constraint.
        String check = "fail_" + d.replace('-', '_');
        jdbc.sql("ALTER TABLE doc_updates ADD CONSTRAINT " + check + " CHECK (doc_id <> '" + d + "' OR seq < 2)").update();
        try {
            CrdtUpdate p2 = priya.type("p-2", 6, " certificates");          // merged into the owner's copy, then the append fails
            await().until(() -> priya.closedReason != null && wen.closedReason != null);
            assertThat(priya.drain()).isEmpty();                               // no ack
            assertThat(wen.drain()).isEmpty();                                 // never relayed
            assertThat(Docs.rows(jdbc, d)).isEqualTo(1);

            // The next join opens the document afresh from the log: only stored text.
            TestEditor reader = TestEditor.join(server, d, "wen", Docs.clientId("wen"), 0);
            assertThat(reader.next("joined").path("seq").asLong()).isEqualTo(1);
            assertThat(reader.copy.text()).isEqualTo("Rotate");

            jdbc.sql("ALTER TABLE doc_updates DROP CONSTRAINT " + check).update();
            TestEditor again = priya.rejoin(server, 1);                         // the outbox resend now succeeds
            again.next("joined");
            again.send("p-2", p2);
            assertThat(again.next("ack").path("seq").asLong()).isEqualTo(2);
            reader.next("update");
            assertThat(reader.copy.text()).isEqualTo("Rotate certificates");
        } finally {
            jdbc.sql("ALTER TABLE doc_updates DROP CONSTRAINT IF EXISTS " + check).update();
        }
    }

    @Test
    void aClientUpdateIdReusedForADifferentEditIsRejected() throws Exception {
        String d = Docs.create(jdbc, "priya:editor", "wen:viewer");
        TestEditor wen = TestEditor.join(server, d, "wen", Docs.clientId("wen"), 0);
        wen.next("joined");
        TestEditor priya = TestEditor.join(server, d, "priya", Docs.clientId("priya"), 0);
        priya.next("joined");
        priya.type("p-1", 0, "Rotate");
        priya.next("ack");
        wen.next("update");

        // A buggy client sends a new edit under the old cid p-1.
        priya.type("p-1", 6, " NOW");
        assertThat(priya.next("reject").path("code").asString()).isEqualTo("bad_update");
        priya.type("p-2", 0, "Then ");                                       // the session keeps working
        assertThat(priya.next("ack").path("seq").asLong()).isEqualTo(2);
        wen.next("update");
        assertThat(wen.drain()).isEmpty();                                     // " NOW" was never relayed

        // The owner reloaded its copy from the log: a joiner gets the stored text without " NOW".
        TestEditor reader = TestEditor.join(server, d, "wen", Docs.clientId("wen"), 0);
        reader.next("joined");
        assertThat(reader.copy.text()).isEqualTo(wen.copy.text()).isEqualTo("Then Rotate");
        assertThat(log.load(d).orElseThrow().doc().text()).isEqualTo("Then Rotate");
    }

    private List<Long> snapshots(String d) {
        return jdbc.sql("SELECT seq FROM doc_snapshots WHERE doc_id = ? ORDER BY seq").param(d).query(Long.class).list();
    }
}
