package com.example.collab;

/** An update the session server refuses to store: undecodable, too large, or not this client's to make. */
public class InvalidUpdateException extends RuntimeException {
    public InvalidUpdateException(String message) {
        super(message);
    }
}
