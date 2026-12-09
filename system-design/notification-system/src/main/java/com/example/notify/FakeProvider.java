package com.example.notify;

import com.example.notify.SendResult.ContactDead;
import com.example.notify.SendResult.NoAnswer;
import com.example.notify.SendResult.OptedOut;
import com.example.notify.SendResult.RetryLater;
import com.example.notify.SendResult.Rejected;
import com.example.notify.SendResult.Sent;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A provider that behaves according to the address, so every outcome can be produced on demand:
 * "gone" -> dead address, "stop" -> opted out, "bad" -> rejected (our bug), and on the first attempt only:
 * "flaky" -> 429 with Retry-After 5 s, "timeout" -> accepted but no answer, "lost" -> no answer, not accepted.
 * Anything else is accepted. Push messages carry a collapse ID: copies with the same one merge on the device.
 */
public class FakeProvider implements Provider {
    private static final Logger log = LoggerFactory.getLogger(FakeProvider.class);

    /** One message the provider accepted. */
    public record Accepted(long deliveryId, String address, String text, String collapseId) {}

    private final String name;
    private final boolean hasLookup;
    private final List<Accepted> accepted = new CopyOnWriteArrayList<>();

    FakeProvider(String name, boolean hasLookup) {
        this.name = name;
        this.hasLookup = hasLookup;
    }

    @Override
    public SendResult send(Delivery d, Rendered msg) {
        String a = d.address();
        boolean first = d.attempts() == 1;
        if (a.contains("gone")) return new ContactDead(d.channel().equals("email") ? "hard_bounce" : "unregistered");
        if (a.contains("stop")) return new OptedOut();
        if (a.contains("bad")) return new Rejected("400 bad request");
        if (a.contains("flaky") && first) return new RetryLater(Duration.ofSeconds(5));
        if (a.contains("lost") && first) return new NoAnswer();
        String collapseId = d.channel().equals("push") ? "n-" + d.notificationId() : null;
        accepted.add(new Accepted(d.id(), a, msg.text(), collapseId));
        log.info("FAKE {} accepted delivery {} to {}{}: {}", name, d.id(), a,
                collapseId == null ? "" : " (collapse-id " + collapseId + ")", msg.text());
        if (a.contains("timeout") && first) return new NoAnswer();   // it took the message; we never heard back
        return new Sent(name + "-" + d.id() + "-" + d.attempts());
    }

    @Override
    public Optional<String> lookup(long deliveryId) {
        if (!hasLookup) throw new UnsupportedOperationException(name + " has no lookup");
        return accepted.stream().filter(m -> m.deliveryId() == deliveryId).findFirst()
                .map(m -> name + "-" + deliveryId + "-found");
    }

    /** Everything this provider accepted, in the order it accepted it. */
    public List<Accepted> accepted() {
        return List.copyOf(accepted);
    }

    /** Everything this provider accepted for one address (tests and the README walkthrough use it). */
    public List<Accepted> acceptedFor(String address) {
        return accepted.stream().filter(m -> m.address().equals(address)).toList();
    }
}
