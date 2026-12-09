package com.example.feed;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Push or pull, per source (article 296). People are always pushed. A page moves to pull above
 * pull-above followers and back to push only below push-below, so a page near the line doesn't flip.
 */
@Component
class FanoutPolicy {
    private final long pullAbove;
    private final long pushBelow;

    FanoutPolicy(@Value("${feed.pull-above}") long pullAbove, @Value("${feed.push-below}") long pushBelow) {
        if (pushBelow > pullAbove) throw new IllegalArgumentException("push-below must not exceed pull-above");
        this.pullAbove = pullAbove;
        this.pushBelow = pushBelow;
    }

    /** {@code src.pulled()} is the page's current mode; the answer is its mode at its current size. */
    boolean pulled(Source src) {
        if (!src.isPage()) return false;
        return src.pulled() ? src.followers() >= pushBelow : src.followers() > pullAbove;
    }
}
