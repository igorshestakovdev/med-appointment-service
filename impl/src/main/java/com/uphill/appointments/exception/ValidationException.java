package com.uphill.appointments.exception;

import org.springframework.http.HttpStatus;

public class ValidationException extends ApiException {

    public ValidationException(String detail) {
        super(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", detail);
    }
}
