package com.uphill.appointments.repository;

import com.uphill.appointments.dto.model.AppointmentDetailsDTO;
import com.uphill.appointments.dto.model.BookingClaimResultDTO;
import com.uphill.appointments.dto.model.DoctorInfoDTO;
import com.uphill.appointments.dto.model.PagedAppointmentsDTO;
import com.uphill.appointments.dto.model.RoomInfoDTO;
import com.uphill.appointments.dto.model.SpecialtyInfoDTO;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

public interface AppointmentRepository {

    BookingClaimResultDTO claimIdempotencyKey(String patientReference, String idempotencyKey, String fingerprint);

    void linkBookingRequest(long requestId, UUID appointmentId);

    Optional<SpecialtyInfoDTO> findSpecialtyByCode(String specialtyCode);

    Optional<DoctorInfoDTO> findAvailableDoctor(long specialtyId, OffsetDateTime startsAt, OffsetDateTime endsAt);

    Optional<RoomInfoDTO> findAvailableRoom(long specialtyId, OffsetDateTime startsAt, OffsetDateTime endsAt);

    long upsertPatient(String reference, String name, String email);

    void insertAppointment(UUID appointmentId, long patientId, String patientName, String patientEmail,
                           long doctorId, String doctorName, long roomId, String roomCode,
                           String specialtyCode, String specialtyName,
                           OffsetDateTime startsAt, OffsetDateTime endsAt);

    Optional<AppointmentDetailsDTO> findAppointmentById(UUID appointmentId);

    PagedAppointmentsDTO listAppointments(int page, int size);

    int deleteBookingRequestsBefore(OffsetDateTime cutoff, int batchSize);
}
