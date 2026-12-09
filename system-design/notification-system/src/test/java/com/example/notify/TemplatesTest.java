package com.example.notify;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class TemplatesTest {
    @Test
    void localeFallsBackToTheLanguageThenEnglish() {
        assertThat(Templates.fallbackChain("de-AT")).containsExactly("de-AT", "de", "en");
        assertThat(Templates.fallbackChain("fr")).containsExactly("fr", "en");
        assertThat(Templates.fallbackChain("en")).containsExactly("en");
    }

    @Test
    void rendersTheClosestLocaleWithTheData() {
        var props = new NotifyProperties(Map.of(), Map.of("order.courier_near", Map.of("push", Map.of(
                "de", "{courier} ist gleich bei dir", "en", "{courier} is almost at your door"))), Map.of());
        Templates templates = new Templates(props);
        assertThat(templates.render(delivery("de-AT"))).isEqualTo(new Rendered("de", "Sam ist gleich bei dir"));
        assertThat(templates.render(delivery("pl-PL"))).isEqualTo(new Rendered("en", "Sam is almost at your door"));
    }

    private static Delivery delivery(String locale) {
        return new Delivery(1, 1, 1, "c-7302", "order.courier_near", "order_updates", "push", "apns", "push.high",
                "apns:7f3a", locale, Map.of("courier", "Sam"), 1, java.time.Instant.MAX);
    }
}
