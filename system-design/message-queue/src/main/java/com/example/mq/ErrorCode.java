package com.example.mq;

/** The errors a client can get, named as in Kafka's protocol, with the HTTP status this project maps them to. */
public enum ErrorCode {
    NOT_ENOUGH_REPLICAS(503),        // acks=all refused before append: ISR smaller than min.insync.replicas
    REQUEST_TIMED_OUT(504),          // appended, but the high watermark didn't pass it in time; retry is safe
    OUT_OF_ORDER_SEQUENCE(409),      // a gap in the producer's sequence numbers
    INVALID_PRODUCER_EPOCH(409),     // an older instance of a producer that was replaced
    NOT_LEADER_OR_FOLLOWER(421),     // produce or consumer fetch sent to a follower
    OFFSET_OUT_OF_RANGE(416),
    CORRUPT_MESSAGE(400),
    INVALID_REQUEST(400);

    final int httpStatus;

    ErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }
}
