package com.uphill.appointments.dto.service;

import java.util.List;
import lombok.Value;

@Value
public class ListAppointmentsResultDTO {

    private List<AppointmentResultDTO> items;
    private int page;
    private int size;
    private long totalElements;
    private int totalPages;
}
