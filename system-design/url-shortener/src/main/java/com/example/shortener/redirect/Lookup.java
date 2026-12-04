package com.example.shortener.redirect;

/** The redirect path's answer for one code. longUrl is set only for ACTIVE. */
public record Lookup(State state, String longUrl) {
    public enum State { ACTIVE, GONE, BLOCKED, UNKNOWN }

    static final Lookup UNKNOWN = new Lookup(State.UNKNOWN, null);
}
