package com.uphill.appointments.api.dto.appointment.list;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class PageMetadata {

    private int number;
    private int size;
    private long totalElements;
    private int totalPages;
}
