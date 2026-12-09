package com.example.objectstore;

/** The PUT's condition, checked inside the metadata commit: If-None-Match: * or If-Match: "etag". */
public record Precondition(boolean ifNoneMatchAny, String ifMatch) {
    public static final Precondition NONE = new Precondition(false, null);

    public static Precondition fromHeaders(String ifNoneMatch, String ifMatch) {
        return new Precondition("*".equals(ifNoneMatch), ifMatch == null ? null : ifMatch.replace("\"", ""));
    }
}
