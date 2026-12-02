package com.uphill.appointments.dto.model;

import java.util.List;
import lombok.Value;

@Value
public class PagedAppointmentsDTO {

    private List<AppointmentDetailsDTO> items;
    private long totalElements;
}
