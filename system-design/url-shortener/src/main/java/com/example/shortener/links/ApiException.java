package com.example.shortener.links;

import org.springframework.http.HttpStatus;

/** An error the API reports as problem details (RFC 9457) with this status. */
public class ApiException extends RuntimeException {
    private final HttpStatus status;

    public ApiException(HttpStatus status, String detail) {
        super(detail);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }

    public static ApiException badRequest(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, detail);
    }

    public static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "No such link");
    }
}
