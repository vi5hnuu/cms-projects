package com.example.hotel;

import org.springframework.http.HttpStatus;

/** An error the API answers with problem details: an HTTP status and a short problem type. */
public class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final String type;

    public ApiException(HttpStatus status, String type, String detail) {
        super(detail);
        this.status = status;
        this.type = type;
    }

    public HttpStatus status() { return status; }
    public String type() { return type; }
}
