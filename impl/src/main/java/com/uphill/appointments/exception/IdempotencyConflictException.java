package com.uphill.appointments.exception;

import org.springframework.http.HttpStatus;

public class IdempotencyConflictException extends ApiException {

    public IdempotencyConflictException(String detail) {
        super(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", detail);
    }
}
