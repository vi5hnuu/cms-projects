package com.example.objectstore;

import org.springframework.http.HttpStatus;

public class PreconditionFailedException extends StoreException {
    public PreconditionFailedException() {
        super(HttpStatus.PRECONDITION_FAILED, "PreconditionFailed", "the If-Match or If-None-Match condition is false");
    }
}
