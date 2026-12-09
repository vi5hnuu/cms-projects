package com.example.hotel;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Errors as problem details: 400 bad request, 404, 409 sold-out / hold-expired, 422 key reused. */
@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemDetail> api(ApiException e) {
        return ReservationController.problem(e.status(), e.type(), e.getMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MissingRequestHeaderException.class})
    ResponseEntity<ProblemDetail> badRequest(Exception e) {
        String detail = switch (e) {
            case MissingRequestHeaderException m -> "Header " + m.getHeaderName() + " is required";
            case HttpMessageNotReadableException m when m.getMostSpecificCause() instanceof IllegalArgumentException bad
                    -> bad.getMessage();                       // HoldRequest's own checks
            default -> "Request body is not valid JSON for this endpoint";
        };
        return ReservationController.problem(HttpStatus.BAD_REQUEST, "bad-request", detail);
    }
}
