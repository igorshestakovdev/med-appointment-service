package com.uphill.appointments.dto.model;

import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.Value;

@Value
public class DeliveryTaskViewDTO {

    private long id;
    private UUID appointmentId;
    private DeliveryAction action;
    private DeliveryState state;
    private int attemptCount;
    private OffsetDateTime nextAttemptAt;
    private String lastError;
    private String blockingReason;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
