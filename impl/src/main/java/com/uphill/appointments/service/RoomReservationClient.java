package com.uphill.appointments.service;

import com.uphill.appointments.dto.model.AppointmentDetailsDTO;

public interface RoomReservationClient {

    void reserveRoom(AppointmentDetailsDTO appointment);
}
