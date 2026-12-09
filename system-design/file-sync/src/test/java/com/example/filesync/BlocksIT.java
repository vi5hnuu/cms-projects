package com.example.filesync;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Content-addressed storage: a block is named by its hash, verified on upload, and stored once per namespace. */
class BlocksIT extends IntegrationTest {

    @Test
    void theServerRefusesBytesThatDontHashToTheirName() {
        long ns = newNamespace();
        byte[] real = bytes(1, 1024);
        String wrongName = Blocks.sha256(bytes(2, 1024));
        Reply put = call("PUT", "/v1/namespaces/" + ns + "/blocks/" + wrongName, real);
        assertThat(put.status()).isEqualTo(400);
        assertThat(stored(ns, wrongName)).isFalse();
    }

    @Test
    void onlyMissingBlocksAreSentAndEachIsStoredOnce() {
        long ns = newNamespace();
        byte[] a = bytes(3, 4096), b = bytes(4, 4096);
        String ha = Blocks.sha256(a), hb = Blocks.sha256(b);

        assertThat(upload(ns, a).status()).isEqualTo(201);
        assertThat(strings(check(ns, ha, hb).body().get("missing"))).containsExactly(hb);

        assertThat(upload(ns, a).status()).isEqualTo(200);      // the same bytes again: already stored
        assertThat(db.sql("SELECT count(*) FROM blocks WHERE ns_id = ?").param(ns).query(Integer.class).single())
                .isEqualTo(1);
    }

    @Test
    void deduplicationStopsAtTheNamespace() {
        long mine = newNamespace(), theirs = newNamespace();
        byte[] a = bytes(5, 4096);
        upload(mine, a);
        // Another namespace must upload it itself: otherwise blocks:check would reveal what other accounts store.
        assertThat(strings(check(theirs, Blocks.sha256(a)).body().get("missing"))).containsExactly(Blocks.sha256(a));
    }
}
