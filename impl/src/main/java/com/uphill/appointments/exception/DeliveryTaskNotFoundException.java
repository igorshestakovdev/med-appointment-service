package com.uphill.appointments.exception;

import org.springframework.http.HttpStatus;

public class DeliveryTaskNotFoundException extends ApiException {

    public DeliveryTaskNotFoundException(long taskId) {
        super(HttpStatus.NOT_FOUND, "DELIVERY_TASK_NOT_FOUND",
                "Delivery task not found: " + taskId);
    }
}
