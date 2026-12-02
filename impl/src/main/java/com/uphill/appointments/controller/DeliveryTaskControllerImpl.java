package com.uphill.appointments.controller;

import com.uphill.appointments.api.dto.delivery.DeliveryTaskData;
import com.uphill.appointments.api.dto.delivery.ListDeliveryTasksResponse;
import com.uphill.appointments.api.resource.DeliveryTaskController;
import com.uphill.appointments.dto.model.DeliveryState;
import com.uphill.appointments.dto.model.DeliveryTaskViewDTO;
import com.uphill.appointments.exception.ValidationException;
import com.uphill.appointments.service.DeliveryService;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class DeliveryTaskControllerImpl implements DeliveryTaskController {

    private final DeliveryService deliveryService;

    @Override
    public ListDeliveryTasksResponse listTasks(UUID appointmentId, String state, int limit) {

        DeliveryState parsedState = parseState(state);
        List<DeliveryTaskData> items = deliveryService.listTasks(appointmentId, parsedState, limit).stream()
                .map(this::toData)
                .toList();

        return new ListDeliveryTasksResponse(items);
    }

    @Override
    public DeliveryTaskData retryTask(long taskId) {

        return toData(deliveryService.retryFailedTask(taskId));
    }

    private DeliveryState parseState(String state) {

        if (state == null || state.isBlank()) {
            return null;
        }

        try {
            return DeliveryState.valueOf(state.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Invalid delivery task state: " + state);
        }
    }

    private DeliveryTaskData toData(DeliveryTaskViewDTO view) {

        return new DeliveryTaskData(
                view.getId(),
                view.getAppointmentId(),
                view.getAction().name(),
                view.getState().name(),
                view.getAttemptCount(),
                view.getNextAttemptAt(),
                view.getLastError(),
                view.getBlockingReason(),
                view.getCreatedAt(),
                view.getUpdatedAt()
        );
    }
}
