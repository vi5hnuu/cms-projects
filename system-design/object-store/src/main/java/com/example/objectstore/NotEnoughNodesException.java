package com.example.objectstore;

import org.springframework.http.HttpStatus;

public class NotEnoughNodesException extends StoreException {
    public NotEnoughNodesException(String message) {
        super(HttpStatus.SERVICE_UNAVAILABLE, "ServiceUnavailable", message);
    }
}
