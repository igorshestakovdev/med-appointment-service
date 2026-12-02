package com.uphill.appointments.api.dto.appointment.list;

import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class AppointmentSummaryData {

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
