package com.example.notify;

import java.util.Map;
import org.springframework.stereotype.Component;

/** The providers by name. Every one is a {@link FakeProvider} here; real ones would speak HTTP/2 and REST. */
@Component
public class Providers {
    private final Map<String, Provider> byName = Map.of(
            "apns", new FakeProvider("apns", false),
            "fcm", new FakeProvider("fcm", false),
            "sms", new FakeProvider("sms", true),
            "email", new FakeProvider("email", true));

    public Provider get(String name) {
        Provider p = byName.get(name);
        if (p == null) throw new IllegalArgumentException("unknown provider " + name);
        return p;
    }
}
