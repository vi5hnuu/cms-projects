package com.example.chat;

import java.util.List;

/** The answer to a sync: which conversations have news, and the user's version to sync from next time. */
public record Changes(List<Item> items, long version) {
    public record Item(String conv, long lastSeq) {
    }
}
