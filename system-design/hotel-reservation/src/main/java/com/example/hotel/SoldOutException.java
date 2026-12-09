package com.example.hotel;

import org.springframework.http.HttpStatus;

/** Some night of the stay has no room left. Unchecked, so Spring rolls back the hold's whole transaction. */
public class SoldOutException extends ApiException {
    public SoldOutException(HoldRequest r) {
        super(HttpStatus.CONFLICT, "sold-out", "No room left for " + r.roomType() + " on at least one night of "
                + r.checkIn() + " to " + r.checkOut());
    }
}
