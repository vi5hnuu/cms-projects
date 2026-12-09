package com.example.wallet;

import java.util.List;

/** What {@code decide} returns: the events to record (maybe none) and the answer for the caller. */
public record Decision(List<Event> events, Object reply) {

    static Decision reply(Object reply) {
        return new Decision(List.of(), reply);
    }

    static Decision of(Event event, Object reply) {
        return new Decision(List.of(event), reply);
    }
}
