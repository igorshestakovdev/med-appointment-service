package com.uphill.appointments.service.impl;

import com.uphill.appointments.config.AppConfig;
import com.uphill.appointments.config.props.IntegrationProperties;
import com.uphill.appointments.dto.model.AppointmentDetailsDTO;
import com.uphill.appointments.service.RoomReservationClient;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class RoomReservationClientImpl implements RoomReservationClient {

    private final RestClient restClient;

    public RoomReservationClientImpl(RestClient.Builder builder, IntegrationProperties properties) {

        this.restClient = AppConfig.createIntegrationRestClient(builder, properties.getRoomBaseUrl(), properties);
    }

    @Override
    public void reserveRoom(AppointmentDetailsDTO appointment) {

        RoomReservationRequest payload = new RoomReservationRequest(
                appointment.getAppointmentId(),
                appointment.getRoomId(),
                appointment.getRoomCode(),
                appointment.getSpecialtyCode(),
                appointment.getStartsAt(),
                appointment.getEndsAt()
        );

        restClient.put()
                .uri("/reservations/{appointmentId}", appointment.getAppointmentId())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .toBodilessEntity();
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RoomReservationRequest {

        private UUID appointmentId;
        private Long roomId;
        private String roomCode;
        private String specialtyCode;
        private OffsetDateTime startsAt;
        private OffsetDateTime endsAt;
    }
}
