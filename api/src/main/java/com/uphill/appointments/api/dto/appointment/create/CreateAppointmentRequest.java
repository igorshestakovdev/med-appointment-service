package com.uphill.appointments.api.dto.appointment.create;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class CreateAppointmentRequest {

    @ToString.Exclude
    @NotNull(message = "Patient details are required")
    @Valid
    private PatientData patient;

    @NotBlank(message = "Specialty code must not be blank")
    @Size(max = 64, message = "Specialty code must not exceed 64 characters")
    private String specialtyCode;

    @NotNull(message = "Start time with explicit UTC offset is required")
    private OffsetDateTime startsAt;
}
