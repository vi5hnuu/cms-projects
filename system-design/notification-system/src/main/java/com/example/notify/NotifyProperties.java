package com.example.notify;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The type catalog, the templates and the provider rates, all from application.yml. */
@ConfigurationProperties("notify")
public record NotifyProperties(
        Map<String, NotificationType> types,
        Map<String, Map<String, Map<String, String>>> templates,   // type -> channel -> locale -> text
        Map<String, Integer> providerRates) {

    public enum Priority { HIGH, NORMAL, BULK }

    public enum QuietHoursRule { IGNORE, DEFER }

    public record NotificationType(String category, Priority priority, List<String> channels, String fallback,
                                   QuietHoursRule quietHours, Duration ttl, List<String> variables) {}
}
