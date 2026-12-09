package com.example.video;

import java.util.Map;
import org.springframework.http.HttpStatus;

/** An error the API answers with problem details: an HTTP status, a short type and optional extra fields. */
public class ApiException extends RuntimeException {
    final HttpStatus status;
    final String type;
    final Map<String, Object> extra;

    public ApiException(HttpStatus status, String type, String detail) {
        this(status, type, detail, Map.of());
    }

    public ApiException(HttpStatus status, String type, String detail, Map<String, Object> extra) {
        super(detail);
        this.status = status;
        this.type = type;
        this.extra = extra;
    }
}
