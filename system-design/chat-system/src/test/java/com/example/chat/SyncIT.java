package com.example.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Connecting: register, then sync (article 298), and sync by version. */
class SyncIT extends IntegrationTest {

    @Test
    void syncReturnsOnlyTheConversationsThatChangedSinceTheDevicesVersion() throws Exception {
        User amara = newUser("Amara"), bao = newUser("Bao"), chidi = newUser("Chidi");
        String direct = newConversation(amara, bao);
        String group = newConversation(amara, bao, chidi);
        send(bao, bao.phone(), direct, "b1", "Bring the map?");
        send(chidi, chidi.phone(), group, "c1", "Who is driving?");
        send(chidi, chidi.phone(), group, "c2", "I can take four");
        awaitFanOut();

        long synced;
        try (TestDevice laptop = connect(amara.laptop(), 0)) {    // a new device syncs from version 0
            JsonNode changes = laptop.next("changes");
            assertThat(changes.path("items").toString())
                    .isEqualTo("[{\"conv\":\"" + direct + "\",\"last_seq\":1},{\"conv\":\"" + group + "\",\"last_seq\":2}]");
            synced = changes.path("version").asLong();
            assertThat(synced).isEqualTo(3);
        }
        send(chidi, chidi.phone(), group, "c3", "Meet at 8");
        awaitFanOut();

        try (TestDevice laptop = connect(amara.laptop(), synced)) {
            JsonNode changes = laptop.next("changes");
            assertThat(changes.path("items").toString()).isEqualTo("[{\"conv\":\"" + group + "\",\"last_seq\":3}]");
            assertThat(changes.path("version").asLong()).isEqualTo(4);
        }
    }

    @Test
    void aMessageStoredWhileTheDeviceIsSyncingArrivesLiveAfterTheSyncAnswer() throws Exception {
        User amara = newUser("Amara"), bao = newUser("Bao");
        String conv = newConversation(amara, bao);
        // The laptop's sync reads member state, then, before its answer goes out, Bao's message is stored
        // and fanned out: too late for the answer. Had the gateway synced first and registered afterwards,
        // nothing would ever bring this message to the laptop until its next reconnect.
        doAnswer(inv -> {
            Changes answer = (Changes) inv.callRealMethod();
            send(bao, bao.phone(), conv, "b1", "Running late?");
            awaitFanOut();
            return answer;
        }).when(sync).changesSince(eq(amara.id()), anyLong());

        try (TestDevice laptop = connect(amara.laptop(), 0)) {
            JsonNode changes = laptop.next("changes");
            assertThat(changes.path("items").size()).isZero();             // the answer doesn't know about it

            JsonNode m = laptop.next("message");                           // held during the sync, then sent
            assertThat(m.path("conv").asString()).isEqualTo(conv);
            assertThat(m.path("seq").asLong()).isEqualTo(1);

            laptop.sendFrame("{\"type\":\"ping\"}");
            laptop.next("pong");                                           // and it came exactly once
        }
    }
}
