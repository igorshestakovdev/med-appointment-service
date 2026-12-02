package com.uphill.appointments.api.dto.delivery;

import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class DeliveryTaskData {

    private Long id;
    private UUID appointmentId;
    private String action;
    private String state;
    private int attemptCount;
    private OffsetDateTime nextAttemptAt;
    private String lastError;
    private String blockingReason;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
