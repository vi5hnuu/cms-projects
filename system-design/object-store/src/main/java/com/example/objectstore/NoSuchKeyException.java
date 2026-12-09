package com.example.objectstore;

import org.springframework.http.HttpStatus;

public class NoSuchKeyException extends StoreException {
    public NoSuchKeyException(String bucket, String key) {
        super(HttpStatus.NOT_FOUND, "NoSuchKey", bucket + "/" + key);
    }
}
