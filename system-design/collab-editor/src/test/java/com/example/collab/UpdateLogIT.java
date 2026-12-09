package com.example.collab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "collab.snapshot-every=5")
@Import(Postgres.class)
class UpdateLogIT {
    @Autowired UpdateLog log;
    @Autowired JdbcClient jdbc;

    private final CrdtDoc doc = new CrdtDoc();

    private Pending pending(String user, String cid) {
        return new Pending(new Participant("ignored", user, user, null), cid, doc.localInsert(0, cid, user));
    }

    @Test
    void appendAssignsGapFreeSeqsAndAResendGetsItsOldSeq() {
        String d = Docs.create(jdbc);
        long epoch = log.claimOwnership(d).orElseThrow();
        Pending l1 = pending("lukas", "l-1");
        assertThat(log.appendBatch(d, epoch, List.of(pending("priya", "p-1"), l1, pending("priya", "p-2"))))
                .containsExactly(1L, 2L, 3L);

        // l-1 again (its ack was lost), a new p-3, and p-3 twice in the same batch.
        Pending p3 = pending("priya", "p-3");
        assertThat(log.appendBatch(d, epoch, List.of(l1, p3, p3))).containsExactly(2L, 4L, 4L);
        assertThat(Docs.rows(jdbc, d)).isEqualTo(4);
        // l-1 reused for a different edit (a client bug): not stored, reported as a mismatch.
        assertThat(log.appendBatch(d, epoch, List.of(pending("lukas", "l-1")))).containsExactly(UpdateLog.MISMATCH);
        assertThat(Docs.rows(jdbc, d)).isEqualTo(4);
        // The same cid from a different author is a different update.
        assertThat(log.appendBatch(d, epoch, List.of(pending("lukas", "p-1")))).containsExactly(5L);
    }

    @Test
    void anOlderEpochCanNoLongerAppend() {
        String d = Docs.create(jdbc);
        long oldOwner = log.claimOwnership(d).orElseThrow();
        assertThat(log.appendBatch(d, oldOwner, List.of(pending("priya", "p-1")))).containsExactly(1L);

        long newOwner = log.claimOwnership(d).orElseThrow();          // a failover: the epoch goes up
        assertThat(newOwner).isEqualTo(oldOwner + 1);
        assertThatThrownBy(() -> log.appendBatch(d, oldOwner, List.of(pending("priya", "p-2"))))
                .isInstanceOf(StaleEpochException.class);
        assertThat(Docs.rows(jdbc, d)).isEqualTo(1);                   // the zombie stored nothing
        assertThat(log.appendBatch(d, newOwner, List.of(pending("priya", "p-2")))).containsExactly(2L);
    }

    @Test
    void openingIsTheNewestSnapshotPlusTheUpdatesAfterIt() {
        String d = Docs.create(jdbc);
        long epoch = log.claimOwnership(d).orElseThrow();
        for (int i = 1; i <= 5; i++) {
            log.appendBatch(d, epoch, List.of(pending("priya", "p-" + i)));
            if (i == 3) log.saveSnapshot(d, 3, doc);
        }
        UpdateLog.Loaded loaded = log.load(d).orElseThrow();
        assertThat(loaded.snapshotSeq()).isEqualTo(3);
        assertThat(loaded.replayed()).isEqualTo(2);
        assertThat(loaded.seq()).isEqualTo(5);
        assertThat(loaded.doc().text()).isEqualTo(doc.text()).isEqualTo("p-5p-4p-3p-2p-1");
    }
}
