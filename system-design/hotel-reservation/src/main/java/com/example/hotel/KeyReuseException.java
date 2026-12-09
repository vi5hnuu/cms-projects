package com.example.hotel;

import org.springframework.http.HttpStatus;

/** The same idempotency key arrived with a different request: a client bug, never a retry. */
public class KeyReuseException extends ApiException {
    public KeyReuseException(String key) {
        super(HttpStatus.UNPROCESSABLE_CONTENT, "idempotency-key-reused",
                "Idempotency-Key " + key + " was already used for a different request");
    }
}
