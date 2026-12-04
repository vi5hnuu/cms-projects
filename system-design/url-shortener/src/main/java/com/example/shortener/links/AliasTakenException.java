package com.example.shortener.links;

import org.springframework.http.HttpStatus;

/** 409: the alias (or a case variant of it) already exists. Generated codes never get here. */
public class AliasTakenException extends ApiException {
    public AliasTakenException(String alias) {
        super(HttpStatus.CONFLICT, "Alias '" + alias + "' is taken");
    }
}
