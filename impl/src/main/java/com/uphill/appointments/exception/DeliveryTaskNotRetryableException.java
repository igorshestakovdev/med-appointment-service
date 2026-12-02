package com.uphill.appointments.exception;

import com.uphill.appointments.dto.model.DeliveryState;
import org.springframework.http.HttpStatus;

public class DeliveryTaskNotRetryableException extends ApiException {

    public DeliveryTaskNotRetryableException(long taskId, DeliveryState currentState) {
        super(HttpStatus.CONFLICT, "DELIVERY_TASK_NOT_RETRYABLE",
                "Delivery task " + taskId + " cannot be retried in state " + currentState);
    }
}
