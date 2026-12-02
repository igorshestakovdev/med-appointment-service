package com.uphill.appointments.api.dto.appointment.list;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ListAppointmentsResponse {

    private List<AppointmentSummaryData> items;
    private PageMetadata page;
}
