package com.example.mq;

public class MqException extends RuntimeException {
    private final ErrorCode code;

    public MqException(ErrorCode code, String detail) {
        super(detail);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }
}
