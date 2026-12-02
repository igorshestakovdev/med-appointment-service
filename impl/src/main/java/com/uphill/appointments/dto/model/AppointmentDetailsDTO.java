package com.uphill.appointments.dto.model;

import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.ToString;
import lombok.Value;

@Value
@ToString(exclude = {"patientName", "patientEmail"})
public class AppointmentDetailsDTO {

    private UUID appointmentId;
    private String patientReference;
    private String patientName;
    private String patientEmail;
    private OffsetDateTime startsAt;
    private OffsetDateTime endsAt;
    private String specialtyCode;
    private String specialtyName;
    private Long doctorId;
    private String doctorName;
    private Long roomId;
    private String roomCode;
}
