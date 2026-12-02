package com.uphill.appointments.exception;

import org.springframework.http.HttpStatus;

public class SpecialtyNotFoundException extends ApiException {

    public SpecialtyNotFoundException(String specialtyCode) {
        super(HttpStatus.NOT_FOUND, "SPECIALTY_NOT_FOUND",
                "Unknown specialty code: " + specialtyCode);
    }
}
