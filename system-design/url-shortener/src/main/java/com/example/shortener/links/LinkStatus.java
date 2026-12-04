package com.example.shortener.links;

import java.util.Locale;

public enum LinkStatus {
    ACTIVE, DISABLED, DELETED, BLOCKED;

    public String db() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static LinkStatus fromDb(String s) {
        return valueOf(s.toUpperCase(Locale.ROOT));
    }
}
