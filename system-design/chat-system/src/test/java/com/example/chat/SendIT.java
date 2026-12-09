package com.example.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** The send transaction of article 299: idempotent, gapless, in commit order, members only. */
class SendIT extends IntegrationTest {

    @Test
    void aRetryWithTheSameClientMessageIdGetsTheSameSeqAndStoresOneRow() {
        User amara = newUser("Amara"), bao = newUser("Bao");
        String conv = newConversation(amara, bao);

        Accepted first = send(amara, amara.phone(), conv, "k9", "Running late");
        Accepted retry = send(amara, amara.phone(), conv, "k9", "Running late");

        assertThat(first.seq()).isEqualTo(1);
        assertThat(retry).isEqualTo(first);
        assertThat(count("SELECT count(*) FROM messages WHERE conversation_id = ?", conv)).isEqualTo(1);
        assertThat(count("SELECT last_seq FROM conversations WHERE conversation_id = ?", conv)).isEqualTo(1);
    }

    @Test
    void concurrentSendersToOneConversationGetSeqsOneToNWithNoGapOrRepeat() throws Exception {
        User a = newUser("Amara"), b = newUser("Bao"), c = newUser("Chidi");
        String conv = newConversation(a, b, c);
        List<User> senders = List.of(a, b, c);

        List<Callable<Accepted>> sends = IntStream.range(0, 60).<Callable<Accepted>>mapToObj(i -> () -> {
            User u = senders.get(i % 3);
            return send(u, i % 2 == 0 ? u.phone() : u.laptop(), conv, "m" + i, "message " + i);
        }).toList();
        List<Object> results = concurrently(sends);

        assertThat(results).allMatch(r -> r instanceof Accepted);
        assertThat(results.stream().mapToLong(r -> ((Accepted) r).seq()).sorted().toArray())
                .containsExactly(LongStream.rangeClosed(1, 60).toArray());
        // Numbers were handed out under the lock, so the stored rows are exactly 1..60 as well.
        assertThat(count("SELECT count(*) FROM messages WHERE conversation_id = ? AND seq BETWEEN 1 AND 60", conv))
                .isEqualTo(60);
    }

    @Test
    void twentyConcurrentRetriesOfOneMessageStoreItOnce() throws Exception {
        User amara = newUser("Amara"), bao = newUser("Bao");
        String conv = newConversation(amara, bao);

        List<Callable<Accepted>> retries = IntStream.range(0, 20)
                .<Callable<Accepted>>mapToObj(i -> () -> send(amara, amara.phone(), conv, "k9", "Running late")).toList();
        List<Object> results = concurrently(retries);

        // Without the lock, the twins would race past findSeq and one would hit the UNIQUE constraint.
        assertThat(results).allMatch(r -> r instanceof Accepted a && a.seq() == 1);
        assertThat(count("SELECT count(*) FROM messages WHERE conversation_id = ?", conv)).isEqualTo(1);
    }

    @Test
    void aNonMemberIsRejectedAndNoSeqIsUsedUp() {
        User amara = newUser("Amara"), bao = newUser("Bao"), chidi = newUser("Chidi");
        String conv = newConversation(amara, bao);

        assertThatThrownBy(() -> send(chidi, chidi.phone(), conv, "k3", "Meet at 8"))
                .isInstanceOf(NotAMemberException.class)
                .hasMessage(chidi.id() + " is not a member of " + conv);
        assertThat(send(bao, bao.phone(), conv, "k7", "Hi").seq()).isEqualTo(1);
    }
}
