package com.uphill.appointments.service;

import com.uphill.appointments.dto.model.DeliveryState;
import com.uphill.appointments.dto.model.DeliveryTaskViewDTO;
import java.util.List;
import java.util.UUID;

public interface DeliveryService {

    int processDueTasks();

    List<DeliveryTaskViewDTO> listTasks(UUID appointmentId, DeliveryState state, int limit);

    void purgeExpiredRecords();

    DeliveryTaskViewDTO retryFailedTask(long taskId);
}
