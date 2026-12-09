package com.example.objectstore;

import org.springframework.http.HttpStatus;

public class CommitDeadlineExceededException extends StoreException {
    public CommitDeadlineExceededException(ObjectId id) {
        super(HttpStatus.BAD_REQUEST, "RequestTimeout", "upload took too long; object " + id + " is past its commit deadline, retry");
    }
}
