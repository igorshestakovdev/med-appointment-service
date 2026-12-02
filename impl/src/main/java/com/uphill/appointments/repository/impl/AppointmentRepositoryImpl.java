package com.uphill.appointments.repository.impl;

import static com.uphill.appointments.persistence.jooq.Tables.APPOINTMENT;
import static com.uphill.appointments.persistence.jooq.Tables.BOOKING_REQUEST;
import static com.uphill.appointments.persistence.jooq.Tables.DOCTOR;
import static com.uphill.appointments.persistence.jooq.Tables.PATIENT;
import static com.uphill.appointments.persistence.jooq.Tables.ROOM;
import static com.uphill.appointments.persistence.jooq.Tables.ROOM_SPECIALTY;
import static com.uphill.appointments.persistence.jooq.Tables.SPECIALTY;

import com.uphill.appointments.dto.model.AppointmentDetailsDTO;
import com.uphill.appointments.dto.model.BookingClaimResultDTO;
import com.uphill.appointments.dto.model.DoctorInfoDTO;
import com.uphill.appointments.dto.model.PagedAppointmentsDTO;
import com.uphill.appointments.dto.model.RoomInfoDTO;
import com.uphill.appointments.dto.model.SpecialtyInfoDTO;
import com.uphill.appointments.repository.AppointmentRepository;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.SelectWhereStep;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AppointmentRepositoryImpl implements AppointmentRepository {

    private final DSLContext dsl;

    @Override
    public BookingClaimResultDTO claimIdempotencyKey(
            String patientReference,
            String idempotencyKey,
            String fingerprint
    ) {

        var inserted = dsl.insertInto(BOOKING_REQUEST)
                .set(BOOKING_REQUEST.PATIENT_REFERENCE, patientReference)
                .set(BOOKING_REQUEST.IDEMPOTENCY_KEY, idempotencyKey)
                .set(BOOKING_REQUEST.REQUEST_FINGERPRINT, fingerprint)
                .onConflict(BOOKING_REQUEST.PATIENT_REFERENCE, BOOKING_REQUEST.IDEMPOTENCY_KEY)
                .doNothing()
                .returning(BOOKING_REQUEST.ID)
                .fetchOne();

        if (inserted != null) {
            return new BookingClaimResultDTO.Claimed(inserted.getId());
        }

        var existing = dsl.select(BOOKING_REQUEST.REQUEST_FINGERPRINT, BOOKING_REQUEST.APPOINTMENT_ID)
                .from(BOOKING_REQUEST)
                .where(BOOKING_REQUEST.PATIENT_REFERENCE.eq(patientReference))
                .and(BOOKING_REQUEST.IDEMPOTENCY_KEY.eq(idempotencyKey))
                .fetchOne();

        if (existing == null) {
            throw new IllegalStateException("Booking request row disappeared after conflict");
        }

        if (fingerprint.equals(existing.get(BOOKING_REQUEST.REQUEST_FINGERPRINT))) {
            UUID appointmentId = existing.get(BOOKING_REQUEST.APPOINTMENT_ID);
            if (appointmentId != null) {
                return new BookingClaimResultDTO.Replay(appointmentId);
            }
            return new BookingClaimResultDTO.InProgress();
        }

        return new BookingClaimResultDTO.FingerprintMismatch();
    }

    @Override
    public void linkBookingRequest(long requestId, UUID appointmentId) {

        int updated = dsl.update(BOOKING_REQUEST)
                .set(BOOKING_REQUEST.APPOINTMENT_ID, appointmentId)
                .where(BOOKING_REQUEST.ID.eq(requestId))
                .execute();

        if (updated != 1) {
            throw new IllegalStateException("Expected 1 booking_request row updated for id=" + requestId + ", got " + updated);
        }
    }

    @Override
    public Optional<SpecialtyInfoDTO> findSpecialtyByCode(String specialtyCode) {

        return dsl.select(SPECIALTY.ID, SPECIALTY.CODE, SPECIALTY.NAME, SPECIALTY.DURATION_MINUTES)
                .from(SPECIALTY)
                .where(SPECIALTY.CODE.eq(specialtyCode))
                .fetchOptional(r -> new SpecialtyInfoDTO(
                        r.get(SPECIALTY.ID),
                        r.get(SPECIALTY.CODE),
                        r.get(SPECIALTY.NAME),
                        r.get(SPECIALTY.DURATION_MINUTES)
                ));
    }

    @Override
    public Optional<DoctorInfoDTO> findAvailableDoctor(
            long specialtyId,
            OffsetDateTime startsAt,
            OffsetDateTime endsAt
    ) {

        return dsl.select(DOCTOR.ID, DOCTOR.NAME, DOCTOR.SPECIALTY_ID)
                .from(DOCTOR)
                .where(DOCTOR.SPECIALTY_ID.eq(specialtyId))
                .andNotExists(
                        DSL.selectOne()
                                .from(APPOINTMENT)
                                .where(APPOINTMENT.DOCTOR_ID.eq(DOCTOR.ID))
                                .and(APPOINTMENT.STARTS_AT.lt(endsAt))
                                .and(APPOINTMENT.ENDS_AT.gt(startsAt))
                )
                // Spread concurrent bookings across eligible doctors to minimize GiST exclusion contention.
                .orderBy(DSL.rand())
                .limit(1)
                .fetchOptional(r -> new DoctorInfoDTO(
                        r.get(DOCTOR.ID),
                        r.get(DOCTOR.NAME),
                        r.get(DOCTOR.SPECIALTY_ID)
                ));
    }

    @Override
    public Optional<RoomInfoDTO> findAvailableRoom(
            long specialtyId,
            OffsetDateTime startsAt,
            OffsetDateTime endsAt
    ) {

        return dsl.select(ROOM.ID, ROOM.CODE)
                .from(ROOM)
                .join(ROOM_SPECIALTY).on(ROOM_SPECIALTY.ROOM_ID.eq(ROOM.ID))
                .where(ROOM_SPECIALTY.SPECIALTY_ID.eq(specialtyId))
                .andNotExists(
                        DSL.selectOne()
                                .from(APPOINTMENT)
                                .where(APPOINTMENT.ROOM_ID.eq(ROOM.ID))
                                .and(APPOINTMENT.STARTS_AT.lt(endsAt))
                                .and(APPOINTMENT.ENDS_AT.gt(startsAt))
                )
                // Spread concurrent bookings across eligible rooms to minimize GiST exclusion contention.
                .orderBy(DSL.rand())
                .limit(1)
                .fetchOptional(r -> new RoomInfoDTO(
                        r.get(ROOM.ID),
                        r.get(ROOM.CODE)
                ));
    }

    @Override
    public long upsertPatient(String reference, String name, String email) {

        var record = dsl.insertInto(PATIENT)
                .set(PATIENT.REFERENCE, reference)
                .set(PATIENT.NAME, name)
                .set(PATIENT.EMAIL, email)
                .onConflict(PATIENT.REFERENCE)
                .doUpdate()
                .set(PATIENT.NAME, name)
                .set(PATIENT.EMAIL, email)
                .returning(PATIENT.ID)
                .fetchOne();

        if (record == null) {
            throw new IllegalStateException("Failed to upsert patient for reference: " + reference);
        }

        return record.getId();
    }

    @Override
    public void insertAppointment(
            UUID appointmentId,
            long patientId,
            String patientName,
            String patientEmail,
            long doctorId,
            String doctorName,
            long roomId,
            String roomCode,
            String specialtyCode,
            String specialtyName,
            OffsetDateTime startsAt,
            OffsetDateTime endsAt
    ) {

        dsl.insertInto(APPOINTMENT)
                .set(APPOINTMENT.ID, appointmentId)
                .set(APPOINTMENT.PATIENT_ID, patientId)
                .set(APPOINTMENT.PATIENT_NAME, patientName)
                .set(APPOINTMENT.PATIENT_EMAIL, patientEmail)
                .set(APPOINTMENT.DOCTOR_ID, doctorId)
                .set(APPOINTMENT.DOCTOR_NAME, doctorName)
                .set(APPOINTMENT.ROOM_ID, roomId)
                .set(APPOINTMENT.ROOM_CODE, roomCode)
                .set(APPOINTMENT.SPECIALTY_CODE, specialtyCode)
                .set(APPOINTMENT.SPECIALTY_NAME, specialtyName)
                .set(APPOINTMENT.STARTS_AT, startsAt)
                .set(APPOINTMENT.ENDS_AT, endsAt)
                .execute();
    }

    @Override
    public Optional<AppointmentDetailsDTO> findAppointmentById(UUID appointmentId) {

        return baseAppointmentSelect()
                .where(APPOINTMENT.ID.eq(appointmentId))
                .fetchOptional(this::mapAppointmentDetails);
    }

    @Override
    public PagedAppointmentsDTO listAppointments(int page, int size) {

        long total = dsl.selectCount()
                .from(APPOINTMENT)
                .fetchOne(0, Long.class);

        List<AppointmentDetailsDTO> items = baseAppointmentSelect()
                .orderBy(APPOINTMENT.STARTS_AT.asc(), APPOINTMENT.ID.asc())
                .limit(size)
                .offset((long) page * size)
                .fetch(this::mapAppointmentDetails);

        return new PagedAppointmentsDTO(items, total);
    }

    @Override
    public int deleteBookingRequestsBefore(OffsetDateTime cutoff, int batchSize) {

        var targetIds = dsl.select(BOOKING_REQUEST.ID)
                .from(BOOKING_REQUEST)
                .where(BOOKING_REQUEST.CREATED_AT.lt(cutoff))
                .orderBy(BOOKING_REQUEST.CREATED_AT.asc(), BOOKING_REQUEST.ID.asc())
                .limit(batchSize);

        return dsl.deleteFrom(BOOKING_REQUEST)
                .where(BOOKING_REQUEST.ID.in(targetIds))
                .execute();
    }

    private SelectWhereStep<?> baseAppointmentSelect() {

        return dsl.select(
                        APPOINTMENT.ID,
                        PATIENT.REFERENCE,
                        APPOINTMENT.PATIENT_NAME,
                        APPOINTMENT.PATIENT_EMAIL,
                        APPOINTMENT.STARTS_AT,
                        APPOINTMENT.ENDS_AT,
                        APPOINTMENT.SPECIALTY_CODE,
                        APPOINTMENT.SPECIALTY_NAME,
                        APPOINTMENT.DOCTOR_ID,
                        APPOINTMENT.DOCTOR_NAME,
                        APPOINTMENT.ROOM_ID,
                        APPOINTMENT.ROOM_CODE
                )
                .from(APPOINTMENT)
                .join(PATIENT).on(PATIENT.ID.eq(APPOINTMENT.PATIENT_ID));
    }

    private AppointmentDetailsDTO mapAppointmentDetails(Record r) {

        return new AppointmentDetailsDTO(
                r.get(APPOINTMENT.ID),
                r.get(PATIENT.REFERENCE),
                r.get(APPOINTMENT.PATIENT_NAME),
                r.get(APPOINTMENT.PATIENT_EMAIL),
                r.get(APPOINTMENT.STARTS_AT).withOffsetSameInstant(ZoneOffset.UTC),
                r.get(APPOINTMENT.ENDS_AT).withOffsetSameInstant(ZoneOffset.UTC),
                r.get(APPOINTMENT.SPECIALTY_CODE),
                r.get(APPOINTMENT.SPECIALTY_NAME),
                r.get(APPOINTMENT.DOCTOR_ID),
                r.get(APPOINTMENT.DOCTOR_NAME),
                r.get(APPOINTMENT.ROOM_ID),
                r.get(APPOINTMENT.ROOM_CODE)
        );
    }
}
