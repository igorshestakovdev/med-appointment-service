package com.uphill.appointments.exception;

import org.springframework.http.HttpStatus;

public class NoCapacityException extends ApiException {

    public NoCapacityException(String detail) {
        super(HttpStatus.CONFLICT, "NO_AVAILABLE_CAPACITY", detail);
    }
}
