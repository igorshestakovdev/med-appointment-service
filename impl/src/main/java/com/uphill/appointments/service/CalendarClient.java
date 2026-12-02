package com.uphill.appointments.service;

import com.uphill.appointments.dto.model.AppointmentDetailsDTO;

public interface CalendarClient {

    void updateDoctorCalendar(AppointmentDetailsDTO appointment);
}
