package com.example.kvstore.model;

/** One member of the cluster: its id ("n1"), its availability zone ("zone-a") and its base URL. */
public record NodeInfo(String id, String zone, String url) {

    /** Parses "n1@zone-a=http://n1:8080". */
    public static NodeInfo parse(String spec) {
        int at = spec.indexOf('@');
        int eq = spec.indexOf('=');
        if (at < 1 || eq < at) {
            throw new IllegalArgumentException("expected id@zone=url, got " + spec);
        }
        return new NodeInfo(spec.substring(0, at).trim(), spec.substring(at + 1, eq).trim(), spec.substring(eq + 1).trim());
    }
}
