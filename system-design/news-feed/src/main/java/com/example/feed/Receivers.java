package com.example.feed;

import java.util.List;

/** The people a post is pushed to, after the audience and blocks were applied. */
record Receivers(List<String> ids) {
    List<List<String>> batches(int size) {
        List<List<String>> out = new java.util.ArrayList<>();
        for (int i = 0; i < ids.size(); i += size) out.add(ids.subList(i, Math.min(i + size, ids.size())));
        return out;
    }
}
