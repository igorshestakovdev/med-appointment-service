package com.uphill.appointments.repository;

import com.uphill.appointments.dto.model.DeliveryState;
import com.uphill.appointments.dto.model.DeliveryTaskItemDTO;
import com.uphill.appointments.dto.model.DeliveryTaskViewDTO;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DeliveryTaskRepository {

    void createInitialTasks(UUID appointmentId, OffsetDateTime now);

    /**
     * Claims due tasks using {@code FOR UPDATE SKIP LOCKED}; {@code EMAIL_NOTIFY} is only eligible
     * once {@code CALENDAR_UPDATE} and {@code ROOM_RESERVE} have both {@code SUCCEEDED}.
     */
    List<DeliveryTaskItemDTO> claimDueTasks(int batchSize, OffsetDateTime now, OffsetDateTime leaseExpiresAt);

    boolean markSucceeded(long taskId, UUID claimToken, OffsetDateTime now);

    boolean markForRetry(long taskId, UUID claimToken, OffsetDateTime nextAttemptAt, String errorMessage,
                         OffsetDateTime now);

    boolean markFailed(long taskId, UUID claimToken, String errorMessage, OffsetDateTime now);

    Optional<Duration> findOldestUnfinishedAge(OffsetDateTime now);

    List<DeliveryTaskViewDTO> findTasks(UUID appointmentId, DeliveryState state, int limit);

    int deleteSucceededTasksBefore(OffsetDateTime cutoff, int batchSize);

    Optional<DeliveryTaskViewDTO> findTaskById(long taskId);

    boolean requeueFailedTask(long taskId, OffsetDateTime now);
}
