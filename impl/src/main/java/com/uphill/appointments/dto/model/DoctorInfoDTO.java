package com.uphill.appointments.dto.model;

import lombok.Value;

@Value
public class DoctorInfoDTO {

    private Long id;
    private String name;
    private Long specialtyId;
}
