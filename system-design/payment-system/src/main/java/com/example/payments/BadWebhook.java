package com.example.payments;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** A delivery that fails verification: answered with 400, and nothing changes. */
@ResponseStatus(HttpStatus.BAD_REQUEST)
public class BadWebhook extends RuntimeException {
    public BadWebhook(String message) {
        super(message);
    }
}
