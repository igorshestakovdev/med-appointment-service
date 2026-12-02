package com.uphill.appointments.dto.model;

import lombok.Value;

@Value
public class SpecialtyInfoDTO {

    private Long id;
    private String code;
    private String name;
    private int durationMinutes;
}
