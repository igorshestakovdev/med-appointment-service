package com.uphill.appointments.dto.service;

import java.time.OffsetDateTime;
import lombok.ToString;
import lombok.Value;

@Value
@ToString(exclude = {"patientName", "patientEmail"})
public class CreateAppointmentCommandDTO {

    private String patientReference;
    private String idempotencyKey;
    private String patientName;
    private String patientEmail;
    private String specialtyCode;
    private OffsetDateTime startsAt;
}
