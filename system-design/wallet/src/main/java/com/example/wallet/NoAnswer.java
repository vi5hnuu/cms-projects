package com.example.wallet;

/**
 * A partition didn't answer in time, or is down. The command may or may not have been applied:
 * the caller must not assume either.
 */
public class NoAnswer extends RuntimeException {
    public NoAnswer(String message) {
        super(message);
    }
}
