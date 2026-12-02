package com.uphill.appointments.api.dto.appointment.create;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class AssignedDoctorData {

    private Long id;
    private String name;
}
