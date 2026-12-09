package com.example.mq;

/** The producer-state check's answer for one batch: append it, answer with the original offset, or refuse it. */
public record Dedup(boolean isDuplicate, long originalOffset, ErrorCode error, String detail) {
    static final Dedup ACCEPT = new Dedup(false, -1, null, null);

    static Dedup duplicate(long originalOffset) {
        return new Dedup(true, originalOffset, null, null);
    }

    static Dedup reject(ErrorCode error, String detail) {
        return new Dedup(false, -1, error, detail);
    }

    void throwIfRejected() {
        if (error != null) throw new MqException(error, detail);
    }
}
