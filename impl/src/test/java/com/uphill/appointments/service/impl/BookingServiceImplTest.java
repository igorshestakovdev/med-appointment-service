package com.uphill.appointments.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

@ExtendWith(MockitoExtension.class)
class BookingServiceImplTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneOffset.UTC);

    @Mock
    private AppointmentRepository appointmentRepository;

    @Mock
    private DeliveryTaskRepository deliveryTaskRepository;

    @Mock
    private TransactionTemplate transactionTemplate;

    private SimpleMeterRegistry meterRegistry;
    private BookingServiceImpl service;

    @BeforeEach
    void setUp() {

        meterRegistry = new SimpleMeterRegistry();
        BookingProperties properties = new BookingProperties(3, 0);
        service = new BookingServiceImpl(
                appointmentRepository,
                deliveryTaskRepository,
                transactionTemplate,
                properties,
                FIXED_CLOCK,
                meterRegistry
        );

        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            TransactionCallback<Object> callback = invocation.getArgument(0);

            return callback.doInTransaction(mock(TransactionStatus.class));
        });
    }

    @Test
    void rejectsNonFutureStartTime() {

        CreateAppointmentCommandDTO command = new CreateAppointmentCommandDTO(
                "user1",
                "key-1",
                "Maria",
                "maria@example.pt",
                "CARDIOLOGY",
                OffsetDateTime.parse("2026-12-02T10:00:00Z")
        );

        when(appointmentRepository.claimIdempotencyKey(anyString(), anyString(), anyString()))
                .thenReturn(new BookingClaimResultDTO.Claimed(1L));

        assertThatThrownBy(() -> service.createAppointment(command))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void throwsNotFoundForUnknownSpecialty() {

        CreateAppointmentCommandDTO command = sampleCommand("UNKNOWN", "2026-12-03T09:00:00Z");

        when(appointmentRepository.claimIdempotencyKey(anyString(), anyString(), anyString()))
                .thenReturn(new BookingClaimResultDTO.Claimed(1L));
        when(appointmentRepository.findSpecialtyByCode("UNKNOWN")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createAppointment(command))
                .isInstanceOf(SpecialtyNotFoundException.class);
    }

    @Test
    void calculatesEndFromSpecialtyDurationAndConfirmsBooking() {

        CreateAppointmentCommandDTO command = sampleCommand("DERMATOLOGY", "2026-12-03T09:00:00Z");

        when(appointmentRepository.claimIdempotencyKey(anyString(), anyString(), anyString()))
                .thenReturn(new BookingClaimResultDTO.Claimed(1L));
        when(appointmentRepository.findSpecialtyByCode("DERMATOLOGY"))
                .thenReturn(Optional.of(new SpecialtyInfoDTO(3L, "DERMATOLOGY", "Dermatology", 20)));
        when(appointmentRepository.findAvailableDoctor(anyLong(), any(), any()))
                .thenReturn(Optional.of(new DoctorInfoDTO(5L, "Dr. Mariana Oliveira", 3L)));
        when(appointmentRepository.findAvailableRoom(anyLong(), any(), any()))
                .thenReturn(Optional.of(new RoomInfoDTO(2L, "ROOM-102")));
        when(appointmentRepository.upsertPatient(anyString(), anyString(), anyString()))
                .thenReturn(10L);

        AppointmentResultDTO response = service.createAppointment(command);

        assertThat(response.getEndsAt()).isEqualTo(OffsetDateTime.parse("2026-12-03T09:20:00Z"));
        assertThat(response.getDoctorName()).isEqualTo("Dr. Mariana Oliveira");
        assertThat(response.getRoomCode()).isEqualTo("ROOM-102");
        verify(deliveryTaskRepository).createInitialTasks(any(UUID.class), any());
        assertThat(meterRegistry.counter("appointments.booked").count()).isEqualTo(1.0);
    }

    @Test
    void replaysExistingAppointmentWithoutCreatingNewTasks() {

        UUID existingId = UUID.randomUUID();
        CreateAppointmentCommandDTO command = sampleCommand("CARDIOLOGY", "2026-12-03T09:00:00Z");

        when(appointmentRepository.claimIdempotencyKey(anyString(), anyString(), anyString()))
                .thenReturn(new BookingClaimResultDTO.Replay(existingId));
        when(appointmentRepository.findAppointmentById(existingId))
                .thenReturn(Optional.of(new AppointmentDetailsDTO(
                        existingId, "user1", "Maria", "maria@example.pt",
                        OffsetDateTime.parse("2026-12-03T09:00:00Z"),
                        OffsetDateTime.parse("2026-12-03T09:30:00Z"),
                        "CARDIOLOGY", "Cardiology", 3L, "Dr. Beatriz Ferreira", 3L, "ROOM-201"
                )));

        AppointmentResultDTO response = service.createAppointment(command);

        assertThat(response.getAppointmentId()).isEqualTo(existingId);
        verify(deliveryTaskRepository, never()).createInitialTasks(any(), any());
        assertThat(meterRegistry.counter("appointments.booked").count()).isZero();
    }

    @Test
    void throwsConflictWhenIdempotencyKeyReusedWithDifferentPayload() {

        CreateAppointmentCommandDTO command = sampleCommand("CARDIOLOGY", "2026-12-03T09:00:00Z");

        when(appointmentRepository.claimIdempotencyKey(anyString(), anyString(), anyString()))
                .thenReturn(new BookingClaimResultDTO.FingerprintMismatch());

        assertThatThrownBy(() -> service.createAppointment(command))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void retriesOnExclusionViolationAndThrows503WhenExhausted() {

        CreateAppointmentCommandDTO command = sampleCommand("CARDIOLOGY", "2026-12-03T09:00:00Z");
        SQLException exclusionSqlEx = new SQLException("overlap", "23P01");

        doThrow(new DataIntegrityViolationException("overlap", exclusionSqlEx))
                .when(transactionTemplate).execute(any());

        assertThatThrownBy(() -> service.createAppointment(command))
                .isInstanceOf(ContentionExhaustedException.class);

        verify(transactionTemplate, times(3)).execute(any());
        assertThat(meterRegistry.counter("appointments.capacity.conflicts").count()).isEqualTo(1.0);
    }

    @Test
    void rejectsStartTimeBeyondMaxBookingHorizon() {

        CreateAppointmentCommandDTO command = sampleCommand("CARDIOLOGY", "2029-12-03T09:00:00Z");

        when(appointmentRepository.claimIdempotencyKey(anyString(), anyString(), anyString()))
                .thenReturn(new BookingClaimResultDTO.Claimed(1L));

        assertThatThrownBy(() -> service.createAppointment(command))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("horizon");
    }

    @Test
    void throwsConflictWhenIdempotencyKeyIsStillInProgress() {

        CreateAppointmentCommandDTO command = sampleCommand("CARDIOLOGY", "2026-12-03T09:00:00Z");

        when(appointmentRepository.claimIdempotencyKey(anyString(), anyString(), anyString()))
                .thenReturn(new BookingClaimResultDTO.InProgress());

        assertThatThrownBy(() -> service.createAppointment(command))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessageContaining("currently being processed");
    }

    @Test
    void throwsWhenNoDoctorOrNoRoomAvailable() {

        CreateAppointmentCommandDTO command = sampleCommand("CARDIOLOGY", "2026-12-03T09:00:00Z");

        when(appointmentRepository.claimIdempotencyKey(anyString(), anyString(), anyString()))
                .thenReturn(new BookingClaimResultDTO.Claimed(1L));
        when(appointmentRepository.findSpecialtyByCode("CARDIOLOGY"))
                .thenReturn(Optional.of(new SpecialtyInfoDTO(1L, "CARDIOLOGY", "Cardiology", 30)));
        when(appointmentRepository.findAvailableDoctor(anyLong(), any(), any()))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createAppointment(command))
                .isInstanceOf(NoCapacityException.class)
                .hasMessageContaining("No doctor available");

        when(appointmentRepository.findAvailableDoctor(anyLong(), any(), any()))
                .thenReturn(Optional.of(new DoctorInfoDTO(2L, "Dr. One", 1L)));
        when(appointmentRepository.findAvailableRoom(anyLong(), any(), any()))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createAppointment(command))
                .isInstanceOf(NoCapacityException.class)
                .hasMessageContaining("No compatible room available");

        assertThat(meterRegistry.counter("appointments.capacity.conflicts").count()).isEqualTo(2.0);
    }

    @Test
    void throwsIllegalStateWhenTransactionReturnsNullOrReplayedAppointmentMissing() {

        CreateAppointmentCommandDTO command = sampleCommand("CARDIOLOGY", "2026-12-03T09:00:00Z");

        doReturn(null).when(transactionTemplate).execute(any());
        assertThatThrownBy(() -> service.createAppointment(command))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("returned null");

        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            TransactionCallback<Object> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        }).when(transactionTemplate).execute(any());

        UUID missingId = UUID.randomUUID();
        when(appointmentRepository.claimIdempotencyKey(anyString(), anyString(), anyString()))
                .thenReturn(new BookingClaimResultDTO.Replay(missingId));
        when(appointmentRepository.findAppointmentById(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createAppointment(command))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Replayed appointment not found");
    }

    @Test
    void rethrowsNonRetryableDataAccessExceptionWithoutRetrying() {

        CreateAppointmentCommandDTO command = sampleCommand("CARDIOLOGY", "2026-12-03T09:00:00Z");
        SQLException uniqueViolation = new SQLException("unique", "23505");

        doThrow(new DataIntegrityViolationException("unique", uniqueViolation))
                .when(transactionTemplate).execute(any());

        assertThatThrownBy(() -> service.createAppointment(command))
                .isInstanceOf(DataIntegrityViolationException.class);

        verify(transactionTemplate, times(1)).execute(any());
    }

    @Test
    void retriesOnDeadlockAndLockNotAvailableWithBackoffAndHandlesInterrupt() {

        BookingProperties backoffProps = new BookingProperties(3, 2);
        BookingServiceImpl backoffService = new BookingServiceImpl(
                appointmentRepository, deliveryTaskRepository, transactionTemplate, backoffProps, FIXED_CLOCK, meterRegistry);

        CreateAppointmentCommandDTO command = sampleCommand("CARDIOLOGY", "2026-12-03T09:00:00Z");

        doThrow(new DataIntegrityViolationException("deadlock", new SQLException("deadlock", "40P01")))
                .doThrow(new DataIntegrityViolationException("lock", new SQLException("lock", "55P03")))
                .doAnswer(invocation -> {
                    @SuppressWarnings("unchecked")
                    TransactionCallback<Object> callback = invocation.getArgument(0);
                    return callback.doInTransaction(mock(TransactionStatus.class));
                })
                .when(transactionTemplate).execute(any());

        when(appointmentRepository.claimIdempotencyKey(anyString(), anyString(), anyString()))
                .thenReturn(new BookingClaimResultDTO.Claimed(1L));
        when(appointmentRepository.findSpecialtyByCode("CARDIOLOGY"))
                .thenReturn(Optional.of(new SpecialtyInfoDTO(1L, "CARDIOLOGY", "Cardiology", 30)));
        when(appointmentRepository.findAvailableDoctor(anyLong(), any(), any()))
                .thenReturn(Optional.of(new DoctorInfoDTO(2L, "Dr. One", 1L)));
        when(appointmentRepository.findAvailableRoom(anyLong(), any(), any()))
                .thenReturn(Optional.of(new RoomInfoDTO(3L, "ROOM-101")));
        when(appointmentRepository.upsertPatient(anyString(), anyString(), anyString())).thenReturn(10L);

        Thread.currentThread().interrupt();
        try {
            AppointmentResultDTO result = backoffService.createAppointment(command);
            assertThat(result.getDoctorId()).isEqualTo(2L);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void throwsContentionExhaustedWhenMaxRetriesIsZero() {

        BookingProperties zeroProps = mock(BookingProperties.class);
        when(zeroProps.getMaxContentionRetries()).thenReturn(0);
        BookingServiceImpl zeroService = new BookingServiceImpl(
                appointmentRepository, deliveryTaskRepository, transactionTemplate, zeroProps, FIXED_CLOCK, meterRegistry);

        assertThatThrownBy(() -> zeroService.createAppointment(sampleCommand("CARDIOLOGY", "2026-12-03T09:00:00Z")))
                .isInstanceOf(ContentionExhaustedException.class)
                .hasMessageContaining("retry budget exhausted");
    }

    @Test
    void listsAppointmentsAndMapsPagedResult() {

        UUID id = UUID.randomUUID();
        AppointmentDetailsDTO details = new AppointmentDetailsDTO(
                id, "user1", "Maria", "maria@example.pt",
                OffsetDateTime.parse("2026-12-03T09:00:00Z"),
                OffsetDateTime.parse("2026-12-03T09:30:00Z"),
                "CARDIOLOGY", "Cardiology", 3L, "Dr. Beatriz Ferreira", 3L, "ROOM-201"
        );
        when(appointmentRepository.listAppointments(1, 2))
                .thenReturn(new PagedAppointmentsDTO(List.of(details), 5));

        ListAppointmentsResultDTO result = service.listAppointments(1, 2);

        assertThat(result.getPage()).isEqualTo(1);
        assertThat(result.getSize()).isEqualTo(2);
        assertThat(result.getTotalElements()).isEqualTo(5);
        assertThat(result.getTotalPages()).isEqualTo(3);
        assertThat(result.getItems()).hasSize(1);
        assertThat(result.getItems().get(0).getAppointmentId()).isEqualTo(id);
    }

    private CreateAppointmentCommandDTO sampleCommand(String specialtyCode, String startsAt) {

        return new CreateAppointmentCommandDTO(
                "user1",
                "key-1",
                "Maria",
                "maria@example.pt",
                specialtyCode,
                OffsetDateTime.parse(startsAt)
        );
    }
}
