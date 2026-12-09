package com.example.filesync;

import java.util.List;

/** The answer to a wait: only which namespaces to look at, never the changes themselves. */
public record WaitResponse(List<String> changed) {
    public static final WaitResponse NOTHING = new WaitResponse(List.of());

    public static WaitResponse changed(long ns) {
        return new WaitResponse(List.of(Long.toString(ns)));
    }

    public static WaitResponse changed(List<Long> namespaces) {
        return new WaitResponse(namespaces.stream().map(String::valueOf).toList());
    }
}
