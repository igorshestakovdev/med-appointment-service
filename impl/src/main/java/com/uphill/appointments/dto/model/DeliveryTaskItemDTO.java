package com.uphill.appointments.dto.model;

import java.util.UUID;
import lombok.Value;

@Value
public class DeliveryTaskItemDTO {

    private Long id;
    private UUID appointmentId;
    private DeliveryAction action;
    private DeliveryState state;
    private int attemptCount;
    private UUID claimToken;
}
