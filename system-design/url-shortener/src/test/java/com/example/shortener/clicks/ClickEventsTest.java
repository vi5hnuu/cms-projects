package com.example.shortener.clicks;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ClickEventsTest {
    @Test
    void flagsPreviewFetchersAndCrawlersButNotBrowsers() {
        assertThat(ClickEvents.isBot("Slackbot-LinkExpanding 1.0 (+https://api.slack.com/robots)")).isTrue();
        assertThat(ClickEvents.isBot("facebookexternalhit/1.1")).isTrue();
        assertThat(ClickEvents.isBot("Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)")).isTrue();
        assertThat(ClickEvents.isBot("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15")).isFalse();
    }
}
