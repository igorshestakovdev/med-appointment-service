package com.uphill.appointments.exception;

import org.springframework.http.HttpStatus;

public class ContentionExhaustedException extends ApiException {

    public ContentionExhaustedException(String detail) {
        super(HttpStatus.SERVICE_UNAVAILABLE, "BOOKING_CONTENTION", detail);
    }
}
