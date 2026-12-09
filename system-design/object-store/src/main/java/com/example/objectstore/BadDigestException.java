package com.example.objectstore;

import org.springframework.http.HttpStatus;

public class BadDigestException extends StoreException {
    public BadDigestException() {
        super(HttpStatus.BAD_REQUEST, "BadDigest", "the body does not match x-amz-checksum-crc32c");
    }
}
