package com.example.shortener.links;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.shortener.AppProperties;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class UrlChecksTest {
    private final UrlValidator validator = new UrlValidator();
    private final SafetyCheck safety = new SafetyCheck(new AppProperties(null, null, 0, Duration.ZERO, Duration.ZERO, 0,
            false, null, List.of("malware.example"), 0, List.of()));

    @Test
    void keepsAValidUrlExactlyAsGiven() {
        String url = "https://shop.example.com/sale/winter?utm_source=sms&utm_campaign=nov";
        assertThat(validator.requireHttpUrl(url)).isEqualTo(url);
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "ftp://files.example.com/a", "https://", "not a url", "mailto:a@example.com"})
    void refusesWhatIsNotAWebUrl(String url) {
        assertThatThrownBy(() -> validator.requireHttpUrl(url)).isInstanceOf(ApiException.class);
    }

    @Test
    void refusesMoreThan8000Bytes() {
        String base = "https://example.com/";
        assertThat(validator.requireHttpUrl(base + "a".repeat(8_000 - base.length()))).hasSize(8_000);
        assertThatThrownBy(() -> validator.requireHttpUrl(base + "a".repeat(8_001 - base.length())))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void blocksListedHostsAndTheirSubdomainsWhateverTheCase() {
        for (String url : List.of("http://malware.example/x", "https://cdn.MALWARE.example./a", "https://Malware.Example")) {
            assertThatThrownBy(() -> safety.requireNotBlocked(url))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).status().value()).isEqualTo(422);
        }
        safety.requireNotBlocked("https://notmalware.example/");   // a different host, not a subdomain
    }
}
