package com.uphill.appointments.service.impl;

import com.uphill.appointments.config.props.BookingProperties;
import com.uphill.appointments.dto.model.AppointmentDetailsDTO;
import com.uphill.appointments.dto.model.BookingClaimResultDTO;
import com.uphill.appointments.dto.model.DoctorInfoDTO;
import com.uphill.appointments.dto.model.PagedAppointmentsDTO;
import com.uphill.appointments.dto.model.RoomInfoDTO;
import com.uphill.appointments.dto.model.SpecialtyInfoDTO;
import com.uphill.appointments.dto.service.AppointmentResultDTO;
import com.uphill.appointments.dto.service.CreateAppointmentCommandDTO;
import com.uphill.appointments.dto.service.ListAppointmentsResultDTO;
import com.uphill.appointments.exception.ContentionExhaustedException;
import com.uphill.appointments.exception.IdempotencyConflictException;
import com.uphill.appointments.exception.NoCapacityException;
import com.uphill.appointments.exception.SpecialtyNotFoundException;
import com.uphill.appointments.exception.ValidationException;
import com.uphill.appointments.repository.AppointmentRepository;
import com.uphill.appointments.repository.DeliveryTaskRepository;
import com.uphill.appointments.service.BookingService;
import com.uphill.appointments.utils.RequestFingerprint;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Service
public class BookingServiceImpl implements BookingService {

    private static final String PG_EXCLUSION_VIOLATION = "23P01";
    private static final String PG_DEADLOCK_DETECTED = "40P01";
    private static final String PG_LOCK_NOT_AVAILABLE = "55P03";

    private final AppointmentRepository appointmentRepository;
    private final DeliveryTaskRepository deliveryTaskRepository;
    private final TransactionTemplate transactionTemplate;
    private final BookingProperties bookingProperties;
    private final Clock clock;
    private final Counter bookedCounter;
    private final Counter conflictCounter;

    public BookingServiceImpl(
            AppointmentRepository appointmentRepository,
            DeliveryTaskRepository deliveryTaskRepository,
            TransactionTemplate transactionTemplate,
            BookingProperties bookingProperties,
            Clock clock,
            MeterRegistry meterRegistry
    ) {

        this.appointmentRepository = appointmentRepository;
        this.deliveryTaskRepository = deliveryTaskRepository;
        this.transactionTemplate = transactionTemplate;
        this.bookingProperties = bookingProperties;
        this.clock = clock;
        this.bookedCounter = Counter.builder("appointments.booked")
                .description("Total confirmed appointments")
                .register(meterRegistry);
        this.conflictCounter = Counter.builder("appointments.capacity.conflicts")
                .description("Booking failures due to capacity exhaustion or contention")
                .register(meterRegistry);
    }

    @Override
    public AppointmentResultDTO createAppointment(CreateAppointmentCommandDTO command) {

        String fingerprint = RequestFingerprint.compute(command);

        int maxAttempts = bookingProperties.getMaxContentionRetries();

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {

            try {

                BookingAttemptOutcome outcome =
                        transactionTemplate.execute(
                                status -> executeBookingAttempt(fingerprint, command)
                        );

                if (outcome == null) {
                    throw new IllegalStateException("Booking transaction returned null");
                }

                if (!outcome.replayed()) {
                    bookedCounter.increment();
                    log.info("Confirmed appointment specialty={} startsAt={}",
                            outcome.details().getSpecialtyCode(), outcome.details().getStartsAt());
                } else {
                    log.info("Replayed existing appointment");
                }

                return toAppointmentResult(outcome.details());

            } catch (DataAccessException ex) {

                if (!isRetryableContention(ex)) {
                    throw ex;
                }

                log.warn("Booking contention on attempt {}/{}", attempt, maxAttempts);

                if (attempt == maxAttempts) {
                    conflictCounter.increment();
                    throw new ContentionExhaustedException(
                            "Unable to allocate appointment due to high concurrency; please retry");
                }

                pauseBeforeRetry();

            } catch (NoCapacityException ex) {
                conflictCounter.increment();
                throw ex;
            }
        }

        throw new ContentionExhaustedException("Booking retry budget exhausted");
    }

    @Override
    @Transactional(readOnly = true)
    public ListAppointmentsResultDTO listAppointments(int page, int size) {

        PagedAppointmentsDTO result = appointmentRepository.listAppointments(page, size);

        List<AppointmentResultDTO> items = result.getItems().stream()
                .map(this::toAppointmentResult)
                .toList();

        int totalPages = (int) Math.ceil((double) result.getTotalElements() / size);

        return new ListAppointmentsResultDTO(items, page, size, result.getTotalElements(), totalPages);
    }

    private BookingAttemptOutcome executeBookingAttempt(String fingerprint, CreateAppointmentCommandDTO command) {

        BookingClaimResultDTO claim =
                appointmentRepository.claimIdempotencyKey(
                        command.getPatientReference(), command.getIdempotencyKey(), fingerprint
                );

        if (claim instanceof BookingClaimResultDTO.Replay replay) {

            MDC.put("appointmentId", replay.getAppointmentId().toString());

            AppointmentDetailsDTO existing =
                    appointmentRepository.findAppointmentById(replay.getAppointmentId())
                            .orElseThrow(() -> new IllegalStateException(
                                    "Replayed appointment not found: " + replay.getAppointmentId())
                            );

            return new BookingAttemptOutcome(existing, true);
        }

        if (claim instanceof BookingClaimResultDTO.FingerprintMismatch) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key was already used with different booking parameters");
        }

        if (claim instanceof BookingClaimResultDTO.InProgress) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key is currently being processed by another request; please retry");
        }

        var nowInstant = clock.instant();
        if (!command.getStartsAt().toInstant().isAfter(nowInstant)) {
            throw new ValidationException("Appointment start time must be in the future");
        }

        var maxHorizon = nowInstant.plus(bookingProperties.getMaxHorizonDays(), ChronoUnit.DAYS);
        if (command.getStartsAt().toInstant().isAfter(maxHorizon)) {
            throw new ValidationException("Appointment start time exceeds maximum booking horizon");
        }

        long requestId = ((BookingClaimResultDTO.Claimed) claim).getRequestId();

        String normalizedSpecialty = command.getSpecialtyCode().trim().toUpperCase(Locale.ROOT);
        SpecialtyInfoDTO specialty =
                appointmentRepository.findSpecialtyByCode(normalizedSpecialty)
                        .orElseThrow(() -> new SpecialtyNotFoundException(normalizedSpecialty));

        OffsetDateTime startsAt = command.getStartsAt();
        OffsetDateTime endsAt;
        try {
            endsAt = startsAt.plusMinutes(specialty.getDurationMinutes());
        } catch (DateTimeException ex) {
            throw new ValidationException("Invalid appointment end time");
        }

        DoctorInfoDTO doctor =
                appointmentRepository.findAvailableDoctor(specialty.getId(), startsAt, endsAt)
                        .orElseThrow(() -> new NoCapacityException(
                                "No doctor available for specialty " + specialty.getCode() + " in the requested timeslot"));

        RoomInfoDTO room = appointmentRepository.findAvailableRoom(specialty.getId(), startsAt, endsAt)
                .orElseThrow(() -> new NoCapacityException(
                        "No compatible room available for specialty " + specialty.getCode() + " in the requested timeslot"));

        String patientName = command.getPatientName().trim();
        String patientEmail = command.getPatientEmail().trim();
        long patientId = appointmentRepository.upsertPatient(command.getPatientReference(), patientName, patientEmail);

        UUID appointmentId = UUID.randomUUID();
        MDC.put("appointmentId", appointmentId.toString());
        OffsetDateTime now = OffsetDateTime.now(clock);

        appointmentRepository.insertAppointment(
                appointmentId,
                patientId,
                patientName,
                patientEmail,
                doctor.getId(),
                doctor.getName(),
                room.getId(),
                room.getCode(),
                specialty.getCode(),
                specialty.getName(),
                startsAt,
                endsAt
        );
        deliveryTaskRepository.createInitialTasks(appointmentId, now);
        appointmentRepository.linkBookingRequest(requestId, appointmentId);

        AppointmentDetailsDTO created = new AppointmentDetailsDTO(
                appointmentId,
                command.getPatientReference(),
                patientName,
                patientEmail,
                startsAt,
                endsAt,
                specialty.getCode(),
                specialty.getName(),
                doctor.getId(),
                doctor.getName(),
                room.getId(),
                room.getCode()
        );

        return new BookingAttemptOutcome(created, false);
    }

    private boolean isRetryableContention(Throwable ex) {

        Throwable current = ex;

        while (current != null) {

            if (current instanceof SQLException sqlEx
                    && (PG_EXCLUSION_VIOLATION.equals(sqlEx.getSQLState())
                    || PG_DEADLOCK_DETECTED.equals(sqlEx.getSQLState())
                    || PG_LOCK_NOT_AVAILABLE.equals(sqlEx.getSQLState()))) {
                return true;
            }

            current = current.getCause();
        }

        return false;
    }

    private void pauseBeforeRetry() {

        long backoffMs = bookingProperties.getRetryBackoffMs();

        if (backoffMs <= 0) {
            return;
        }

        long half = backoffMs / 2;
        long jitteredMs = half + ThreadLocalRandom.current().nextLong(Math.max(1, backoffMs - half + 1));

        try {
            Thread.sleep(jitteredMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private AppointmentResultDTO toAppointmentResult(AppointmentDetailsDTO details) {

        return new AppointmentResultDTO(
                details.getAppointmentId(),
                details.getPatientReference(),
                details.getStartsAt(),
                details.getEndsAt(),
                details.getSpecialtyCode(),
                details.getSpecialtyName(),
                details.getDoctorId(),
                details.getDoctorName(),
                details.getRoomId(),
                details.getRoomCode()
        );
    }

    private record BookingAttemptOutcome(AppointmentDetailsDTO details, boolean replayed) {
    }
}
