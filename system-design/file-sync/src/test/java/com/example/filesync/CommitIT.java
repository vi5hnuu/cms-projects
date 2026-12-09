package com.example.filesync;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.filesync.sync.SyncPlanner;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The commit protocol of article 307: contents before metadata, parent revisions, conflicted copies, the journal. */
class CommitIT extends IntegrationTest {
    static final int MIB4 = 4_194_304, TAIL = 1_500_000;
    static final String PLAN = "/Projects/garden-plan.xlsx";

    @Test
    void theGardenPlanRound() {
        long ns = newNamespace();
        byte[] a1f3 = bytes(11, MIB4), b27c = bytes(12, MIB4), c90e = bytes(13, TAIL);
        byte[] b5d1 = bytes(14, MIB4), e440 = bytes(15, TAIL);
        String ha1f3 = Blocks.sha256(a1f3), hb27c = Blocks.sha256(b27c), hc90e = Blocks.sha256(c90e);
        String hb5d1 = Blocks.sha256(b5d1), he440 = Blocks.sha256(e440);

        // rev 1: the laptop uploads three blocks and commits a new file; the server assigns its ID.
        for (byte[] b : List.of(a1f3, b27c, c90e)) upload(ns, b);
        Reply first = commit(ns, null, PLAN, 0, "dev_lap7", ha1f3, hb27c, hc90e);
        assertThat(first.status()).isEqualTo(200);
        String fileId = first.body().get("file_id").asString();
        assertThat(first.body().get("rev").asInt()).isEqualTo(1);
        assertThat(first.body().get("seq").asLong()).isEqualTo(1);

        // The laptop edits the middle: committing before uploading the new block is refused with its name.
        Reply early = commit(ns, fileId, PLAN, 1, "dev_lap7", ha1f3, hb5d1, hc90e);
        assertThat(early.status()).isEqualTo(422);
        assertThat(strings(early.body().get("missing"))).containsExactly(hb5d1);

        // check -> only h-b5d1 is missing -> upload it -> the same commit succeeds as rev 2.
        assertThat(strings(check(ns, ha1f3, hb5d1, hc90e).body().get("missing"))).containsExactly(hb5d1);
        upload(ns, b5d1);
        Reply second = commit(ns, fileId, PLAN, 1, "dev_lap7", ha1f3, hb5d1, hc90e);
        assertThat(second.body().get("rev").asInt()).isEqualTo(2);
        assertThat(second.body().get("seq").asLong()).isEqualTo(2);

        // The phone edited rev 1 offline. Its commit is a conflict, so it keeps its version as a conflicted copy.
        upload(ns, e440);
        Reply stale = commit(ns, fileId, PLAN, 1, "phone", ha1f3, hb27c, he440);
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.body().get("current_rev").asInt()).isEqualTo(2);
        String copy = SyncPlanner.conflictedCopyName(PLAN, "phone");
        assertThat(copy).isEqualTo("/Projects/garden-plan (phone's conflicted copy).xlsx");
        Reply kept = commit(ns, null, copy, 0, "phone", ha1f3, hb27c, he440);
        assertThat(kept.body().get("seq").asLong()).isEqualTo(3);

        // A device at cursor 1 receives exactly entries 2 and 3, in order, with their block lists.
        JsonNode changes = call("GET", "/v1/namespaces/" + ns + "/changes?cursor=1", null).body();
        assertThat(changes.get("entries").valueStream().map(e -> e.get("seq").asLong())).containsExactly(2L, 3L);
        assertThat(changes.get("entries").get(1).get("path").asString()).isEqualTo(copy);
        assertThat(strings(changes.get("entries").get(0).get("blocks"))).containsExactly(ha1f3, hb5d1, hc90e);
        assertThat(changes.get("cursor").asLong()).isEqualTo(3);

        // Three versions of a 9.9 MB file, but each distinct block is stored once (article 307's numbers).
        assertThat(db.sql("SELECT sum(size) FROM revisions WHERE ns_id = ?").param(ns).query(Long.class).single())
                .isEqualTo(29_665_824L);
        assertThat(db.sql("SELECT sum(size) FROM blocks WHERE ns_id = ?").param(ns).query(Long.class).single())
                .isEqualTo(15_582_912L);

        // A name that differs only in case is refused: Windows and macOS couldn't hold both.
        assertThat(commit(ns, null, "/projects/GARDEN-PLAN.xlsx", 0, "linux", ha1f3).status()).isEqualTo(409);
    }

    @Test
    void tenDevicesCommittingOnTheSameRevisionProduceOneWinner() throws Exception {
        long ns = newNamespace();
        List<String> hashes = new ArrayList<>();
        for (int i = 0; i <= 10; i++) {
            byte[] b = bytes(100 + i, 512);
            upload(ns, b);
            hashes.add(Blocks.sha256(b));
        }
        String fileId = commit(ns, null, "/notes.txt", 0, "laptop", hashes.get(0)).body().get("file_id").asString();

        CountDownLatch go = new CountDownLatch(1);
        List<Future<Reply>> replies = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 1; i <= 10; i++) {
                String block = hashes.get(i), device = "device-" + i;
                Callable<Reply> edit = () -> {
                    go.await();
                    return commit(ns, fileId, "/notes.txt", 1, device, block);
                };
                replies.add(pool.submit(edit));
            }
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Reply> r : replies) statuses.add(r.get().status());
            assertThat(statuses).filteredOn(s -> s == 200).hasSize(1);
            assertThat(statuses).filteredOn(s -> s == 409).hasSize(9);
        }
        assertThat(db.sql("SELECT count(*) FROM journal WHERE ns_id = ?").param(ns).query(Integer.class).single())
                .isEqualTo(2);
    }
}
