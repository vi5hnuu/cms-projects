package com.example.filesync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** The wait endpoint's logic without HTTP: registration order, cursors, unregistering. */
class WaitTest {
    final NamespaceHeads heads = new NamespaceHeads();
    final WaitController waits = new WaitController(heads);

    @Test
    void aDeviceThatIsAlreadyBehindIsAnsweredAtOnce() {
        heads.advance(7002, 15);
        var result = waits.await("7001:2,7002:14", 90);
        assertThat(result.getResult()).isEqualTo(new WaitResponse(List.of("7002")));
    }

    @Test
    void aWaitIsAnsweredByTheNextCommitInOneOfItsNamespaces() {
        heads.advance(7001, 2);
        var result = waits.await("7001:2,7002:15", 90);
        assertThat(result.hasResult()).isFalse();
        heads.advance(7003, 9);                    // not one of ours
        assertThat(result.hasResult()).isFalse();
        heads.advance(7001, 3);
        assertThat(result.getResult()).isEqualTo(new WaitResponse(List.of("7001")));
    }

    /**
     * The race the article warns about: a commit lands right after the check found nothing new. Because the wait
     * registered *before* checking, the commit still wakes it. (Swap the two steps in WaitController and this fails:
     * the commit would find no one registered, and the device would sleep until its timeout.)
     */
    @Test
    void aCommitLandingRightAfterTheCheckIsNotMissed() {
        NamespaceHeads racy = new NamespaceHeads() {
            @Override
            public List<Long> behind(Map<Long, Long> wanted) {
                List<Long> nothingYet = super.behind(wanted);
                advance(7001, 3);                  // the commit arrives between the check and the return
                return nothingYet;
            }
        };
        racy.advance(7001, 2);
        var result = new WaitController(racy).await("7001:2", 90);
        assertThat(result.getResult()).isEqualTo(new WaitResponse(List.of("7001")));
    }

    @Test
    void cancelledSubscriptionsAreForgotten() {
        var sub = heads.subscribe(Map.of(7001L, 0L), ns -> { });
        assertThat(heads.waiting()).isEqualTo(1);
        sub.cancel();
        assertThat(heads.waiting()).isZero();
    }

    @Test
    void cursorsAndJitter() {
        assertThat(Cursors.parse("7001:2,7002:15")).containsExactly(Map.entry(7001L, 2L), Map.entry(7002L, 15L));
        assertThatThrownBy(() -> Cursors.parse("7001")).isInstanceOf(ResponseStatusException.class);
        for (int i = 0; i < 100; i++) assertThat(WaitController.jittered(90)).isBetween(90_000L, 120_000L);
    }
}
