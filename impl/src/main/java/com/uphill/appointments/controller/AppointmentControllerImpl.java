package com.uphill.appointments.controller;

import com.uphill.appointments.api.dto.appointment.create.AssignedDoctorData;
import com.uphill.appointments.api.dto.appointment.create.AssignedRoomData;
import com.uphill.appointments.api.dto.appointment.create.CreateAppointmentRequest;
import com.uphill.appointments.api.dto.appointment.create.CreateAppointmentResponse;
import com.uphill.appointments.api.dto.appointment.list.AppointmentSummaryData;
import com.uphill.appointments.api.dto.appointment.list.ListAppointmentsResponse;
import com.uphill.appointments.api.dto.appointment.list.PageMetadata;
import com.uphill.appointments.api.resource.AppointmentController;
import com.uphill.appointments.dto.service.AppointmentResultDTO;
import com.uphill.appointments.dto.service.CreateAppointmentCommandDTO;
import com.uphill.appointments.dto.service.ListAppointmentsResultDTO;
import com.uphill.appointments.service.BookingService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class AppointmentControllerImpl implements AppointmentController {

    private final BookingService bookingService;

    @Override
    public CreateAppointmentResponse createAppointment(String idempotencyKey, CreateAppointmentRequest request) {

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String patientReference = auth.getName();

        CreateAppointmentCommandDTO command = new CreateAppointmentCommandDTO(
                patientReference,
                idempotencyKey,
                request.getPatient().getName(),
                request.getPatient().getEmail(),
                request.getSpecialtyCode(),
                request.getStartsAt()
        );

        return toCreateResponse(bookingService.createAppointment(command));
    }

    @Override
    public ListAppointmentsResponse listAppointments(int page, int size) {

        ListAppointmentsResultDTO result = bookingService.listAppointments(page, size);
        List<AppointmentSummaryData> items = result.getItems().stream()
                .map(this::toSummaryData)
                .toList();

        return new ListAppointmentsResponse(
                items,
                new PageMetadata(result.getPage(), result.getSize(), result.getTotalElements(), result.getTotalPages())
        );
    }

    private CreateAppointmentResponse toCreateResponse(AppointmentResultDTO result) {

        return new CreateAppointmentResponse(
                result.getAppointmentId(),
                result.getStartsAt(),
                result.getEndsAt(),
                result.getSpecialtyCode(),
                result.getSpecialtyName(),
                new AssignedDoctorData(result.getDoctorId(), result.getDoctorName()),
                new AssignedRoomData(result.getRoomId(), result.getRoomCode())
        );
    }

    private AppointmentSummaryData toSummaryData(AppointmentResultDTO result) {

        return new AppointmentSummaryData(
                result.getAppointmentId(),
                result.getPatientReference(),
                result.getStartsAt(),
                result.getEndsAt(),
                result.getSpecialtyCode(),
                result.getSpecialtyName(),
                result.getDoctorId(),
                result.getDoctorName(),
                result.getRoomId(),
                result.getRoomCode()
        );
    }
}
