package com.uphill.appointments.api.dto.appointment.create;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class PatientData {

    @ToString.Exclude
    @NotBlank(message = "Patient name must not be blank")
    @Size(max = 200, message = "Patient name must not exceed 200 characters")
    private String name;

    @ToString.Exclude
    @NotBlank(message = "Patient email must not be blank")
    @Email(message = "Patient email must be a valid email address")
    @Size(max = 320, message = "Patient email must not exceed 320 characters")
    private String email;
}
