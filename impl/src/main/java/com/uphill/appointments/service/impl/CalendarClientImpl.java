package com.uphill.appointments.service.impl;

import com.uphill.appointments.config.AppConfig;
import com.uphill.appointments.config.props.IntegrationProperties;
import com.uphill.appointments.dto.model.AppointmentDetailsDTO;
import com.uphill.appointments.service.CalendarClient;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class CalendarClientImpl implements CalendarClient {

    private final RestClient restClient;

    public CalendarClientImpl(RestClient.Builder builder, IntegrationProperties properties) {

        this.restClient = AppConfig.createIntegrationRestClient(builder, properties.getCalendarBaseUrl(), properties);
    }

    @Override
    public void updateDoctorCalendar(AppointmentDetailsDTO appointment) {

        CalendarUpdateRequest payload = new CalendarUpdateRequest(
                appointment.getAppointmentId(),
                appointment.getDoctorId(),
                appointment.getDoctorName(),
                appointment.getSpecialtyCode(),
                appointment.getStartsAt(),
                appointment.getEndsAt()
        );

        restClient.put()
                .uri("/calendar/appointments/{appointmentId}", appointment.getAppointmentId())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .toBodilessEntity();
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CalendarUpdateRequest {

        private UUID appointmentId;
        private Long doctorId;
        private String doctorName;
        private String specialtyCode;
        private OffsetDateTime startsAt;
        private OffsetDateTime endsAt;
    }
}
