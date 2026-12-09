package com.example.payments;

import org.springframework.http.HttpStatus;

/** An error the API answers with problem details; {@code paymentId} names the payment it is about, if any. */
public class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final String paymentId;

    public ApiException(HttpStatus status, String detail, String paymentId) {
        super(detail);
        this.status = status;
        this.paymentId = paymentId;
    }

    public HttpStatus status() { return status; }
    public String paymentId() { return paymentId; }
}
