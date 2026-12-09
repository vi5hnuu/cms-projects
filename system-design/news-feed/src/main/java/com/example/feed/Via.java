package com.example.feed;

/** How a post reached a viewer's candidates; the read-time check asks whether that path still exists. */
enum Via {
    FRIEND("friend"), PAGE("page"), SELF("own");

    final String reason;   // the "reason" shown with a feed item

    Via(String reason) {
        this.reason = reason;
    }
}
