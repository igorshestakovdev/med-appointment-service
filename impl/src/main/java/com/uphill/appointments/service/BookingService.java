package com.uphill.appointments.service;

import com.uphill.appointments.dto.service.AppointmentResultDTO;
import com.uphill.appointments.dto.service.CreateAppointmentCommandDTO;
import com.uphill.appointments.dto.service.ListAppointmentsResultDTO;

public interface BookingService {

    AppointmentResultDTO createAppointment(CreateAppointmentCommandDTO command);

    ListAppointmentsResultDTO listAppointments(int page, int size);
}
