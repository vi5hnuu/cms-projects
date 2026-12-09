package com.example.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.JsonNode;

/** One stored message, every member (articles 298 and 300), end to end through the WebSocket gateway. */
class FanOutIT extends IntegrationTest {
    @Autowired StringRedisTemplate redis;

    @Test
    void aGroupMessageReachesEveryOtherDeviceIncludingTheSendersLaptopAndPushesTheOfflineMembers() throws Exception {
        User amara = newUser("Amara"), bao = newUser("Bao"), chidi = newUser("Chidi"), dana = newUser("Dana");
        String conv = newConversation(amara, bao, chidi, dana);
        try (TestDevice phone = connect(amara.phone(), 0); TestDevice laptop = connect(amara.laptop(), 0);
             TestDevice baoPhone = connect(bao.phone(), 0)) {
            phone.next("changes");
            laptop.next("changes");
            baoPhone.next("changes");

            phone.send(conv, "k9", "Running late");

            JsonNode accepted = phone.next("accepted");
            assertThat(accepted.path("client_msg_id").asString()).isEqualTo("k9");
            assertThat(accepted.path("seq").asLong()).isEqualTo(1);
            for (TestDevice d : new TestDevice[] {laptop, baoPhone}) {   // the laptop gets an echo
                JsonNode m = d.next("message");
                assertThat(m.path("seq").asLong()).isEqualTo(1);
                assertThat(m.path("sender").asString()).isEqualTo(amara.id());
                assertThat(m.path("body").asString()).isEqualTo("Running late");
            }
            // Only the members with no connected device get a doorbell.
            await().atMost(Duration.ofSeconds(10)).until(() -> pushes(conv).size() == 2);
            assertThat(pushes(conv)).extracting(PushRequest::userId).containsExactlyInAnyOrder(chidi.id(), dana.id());

            // The sending phone never gets its own message back: the next frame it sees is Bao's reply.
            baoPhone.send(conv, "b1", "Me too");
            assertThat(baoPhone.next("accepted").path("seq").asLong()).isEqualTo(2);
            assertThat(phone.next("message").path("seq").asLong()).isEqualTo(2);
        }
    }

    @Test
    void resendingAfterAReconnectGetsTheSameSeqAndNobodySeesItTwice() throws Exception {
        User amara = newUser("Amara"), bao = newUser("Bao");
        String conv = newConversation(amara, bao);
        try (TestDevice baoPhone = connect(bao.phone(), 0)) {
            baoPhone.next("changes");
            TestDevice phone = connect(amara.phone(), 0);
            phone.next("changes");
            phone.send(conv, "k9", "Running late");
            assertThat(phone.next("accepted").path("seq").asLong()).isEqualTo(1);
            phone.close();             // the accepted frame could just as well have been lost with the connection

            try (TestDevice again = connect(amara.phone(), 0)) {
                again.next("changes");
                again.send(conv, "k9", "Running late");                       // resent with its original ID
                assertThat(again.next("accepted").path("seq").asLong()).isEqualTo(1);
                again.send(conv, "k10", "Bring snacks");
                assertThat(again.next("accepted").path("seq").asLong()).isEqualTo(2);

                // The relay works in order, so a second copy of seq 1 would arrive before seq 2.
                assertThat(baoPhone.next("message").path("seq").asLong()).isEqualTo(1);
                assertThat(baoPhone.next("message").path("seq").asLong()).isEqualTo(2);

                // The old connection's cleanup left the new registration alone: live delivery still works.
                baoPhone.send(conv, "b1", "OK");
                assertThat(again.next("message").path("seq").asLong()).isEqualTo(3);
            }
        }
    }

    @Test
    void aNonMemberGetsARejectedFrame() throws Exception {
        User amara = newUser("Amara"), bao = newUser("Bao"), chidi = newUser("Chidi");
        String conv = newConversation(amara, bao);
        try (TestDevice chidiPhone = connect(chidi.phone(), 0)) {
            chidiPhone.next("changes");
            chidiPhone.send(conv, "k3", "Meet at 8");
            JsonNode rejected = chidiPhone.next("rejected");
            assertThat(rejected.path("code").asString()).isEqualTo("not_a_member");
            assertThat(rejected.path("client_msg_id").asString()).isEqualTo("k3");
        }
    }

    @Test
    void aDeviceOnACrashedGatewayCountsAsOfflineOnceTheLeaseExpires() {
        User amara = newUser("Amara"), bao = newUser("Bao");
        String conv = newConversation(amara, bao);
        redis.opsForValue().set("gw:gw-crashed", "alive", Duration.ofMillis(300));   // never renewed again
        registry.register(bao.id(), new DeviceRoute(bao.phone(), "gw-crashed", 7));
        await().atMost(Duration.ofSeconds(5)).until(() -> registry.devices(bao.id()).isEmpty());

        send(amara, amara.phone(), conv, "k1", "Are you there?");

        await().atMost(Duration.ofSeconds(10)).until(() -> pushes(conv).size() == 1);
        assertThat(pushes(conv).getFirst()).isEqualTo(new PushRequest(bao.id(), conv, 1));
    }

    @Test
    void aReplayedEventChangesMemberStateOnlyOnce() {
        User amara = newUser("Amara"), bao = newUser("Bao");
        String conv = newConversation(amara, bao);
        send(amara, amara.phone(), conv, "k1", "Hi");
        awaitFanOut();
        long before = version(bao);
        MessageStored replay = new MessageStored(conv, 1, amara.id(), amara.phone(), "text", null, "Hi");

        worker.onMessageStored(replay);     // the relay crashed after the worker ran, before deleting the row

        assertThat(version(bao)).isEqualTo(before);
        assertThat(count("SELECT last_seq FROM members WHERE conversation_id = ? AND user_id = ?", conv, bao.id()))
                .isEqualTo(1);
    }
}
