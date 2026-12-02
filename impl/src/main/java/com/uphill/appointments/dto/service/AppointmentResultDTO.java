package com.uphill.appointments.dto.service;

import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.Value;

@Value
public class AppointmentResultDTO {

    private UUID appointmentId;
    private String patientReference;
    private OffsetDateTime startsAt;
    private OffsetDateTime endsAt;
    private String specialtyCode;
    private String specialtyName;
    private Long doctorId;
    private String doctorName;
    private Long roomId;
    private String roomCode;
}
