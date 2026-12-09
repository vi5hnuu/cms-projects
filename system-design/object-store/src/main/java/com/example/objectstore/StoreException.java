package com.example.objectstore;

import org.springframework.http.HttpStatus;

/** An error with the S3 status and code the API answers with. */
public class StoreException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public StoreException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
