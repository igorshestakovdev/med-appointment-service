package com.uphill.appointments.api.dto.appointment.create;

import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class CreateAppointmentResponse {

    private UUID appointmentId;
    private OffsetDateTime startsAt;
    private OffsetDateTime endsAt;
    private String specialtyCode;
    private String specialtyName;
    private AssignedDoctorData doctor;
    private AssignedRoomData room;
}
