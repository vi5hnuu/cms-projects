package com.example.adclicks;

import java.util.HashSet;
import java.util.Set;

/** The classifier's state for one impression: every click ID seen so far and the click currently billed. */
public record Seen(Set<String> clickIds, Click billed) {
    public static final Seen NONE = new Seen(Set.of(), null);

    public boolean has(String clickId) {
        return clickIds.contains(clickId);
    }

    Seen with(Click c, Click nowBilled) {
        Set<String> ids = new HashSet<>(clickIds);
        ids.add(c.clickId());
        return new Seen(ids, nowBilled);
    }
}
