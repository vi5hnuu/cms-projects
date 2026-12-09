package com.example.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The registry of article 299: the reconnect race and gateway leases. */
class RegistryIT extends IntegrationTest {
    @Autowired StringRedisTemplate redis;

    @Test
    void theOldConnectionsCleanupDoesNotRemoveTheNewRegistration() {
        User amara = newUser("Amara");
        lease("gw-17", Duration.ofSeconds(30));
        lease("gw-22", Duration.ofSeconds(30));
        DeviceRoute old = new DeviceRoute(amara.laptop(), "gw-17", 83);
        DeviceRoute reconnected = new DeviceRoute(amara.laptop(), "gw-22", 91);

        registry.register(amara.id(), old);
        registry.register(amara.id(), reconnected);       // the laptop is back, through another gateway
        boolean removed = registry.unregister(amara.id(), old);   // gw-17 notices the dead socket late

        assertThat(removed).isFalse();
        assertThat(registry.devices(amara.id())).containsExactly(reconnected);
        assertThat(registry.unregister(amara.id(), reconnected)).isTrue();
        assertThat(registry.devices(amara.id())).isEmpty();
    }

    @Test
    void entriesOfAGatewayWhoseLeaseExpiredAreIgnored() {
        User bao = newUser("Bao");
        lease("gw-dying", Duration.ofMillis(500));       // the gateway stops renewing: it crashed
        registry.register(bao.id(), new DeviceRoute(bao.phone(), "gw-dying", 1));
        registry.register(bao.id(), new DeviceRoute(bao.laptop(), "gw-test", 1));   // this test app renews its lease

        assertThat(registry.devices(bao.id())).hasSize(2);
        await().atMost(Duration.ofSeconds(5)).until(() -> registry.devices(bao.id()).size() == 1);
        assertThat(registry.devices(bao.id()).getFirst().gatewayId()).isEqualTo("gw-test");
    }

    private void lease(String gateway, Duration ttl) {
        redis.opsForValue().set("gw:" + gateway, "alive", ttl);
    }
}
