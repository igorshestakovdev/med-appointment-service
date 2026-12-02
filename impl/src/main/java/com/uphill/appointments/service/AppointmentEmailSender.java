package com.uphill.appointments.service;

import com.uphill.appointments.dto.model.AppointmentDetailsDTO;

public interface AppointmentEmailSender {

    void sendConfirmation(AppointmentDetailsDTO appointment);
}
