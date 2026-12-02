package com.uphill.appointments.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.uphill.appointments.config.props.DeliveryProperties;
import com.uphill.appointments.dto.model.AppointmentDetailsDTO;
import com.uphill.appointments.dto.model.DeliveryAction;
import com.uphill.appointments.dto.model.DeliveryState;
import com.uphill.appointments.dto.model.DeliveryTaskItemDTO;
import com.uphill.appointments.dto.model.DeliveryTaskViewDTO;
import com.uphill.appointments.exception.DeliveryTaskNotFoundException;
import com.uphill.appointments.exception.DeliveryTaskNotRetryableException;
import com.uphill.appointments.repository.AppointmentRepository;
import com.uphill.appointments.repository.DeliveryTaskRepository;
import com.uphill.appointments.service.AppointmentEmailSender;
import com.uphill.appointments.service.CalendarClient;
import com.uphill.appointments.service.RoomReservationClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailSendException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

@ExtendWith(MockitoExtension.class)
class DeliveryServiceImplTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneOffset.UTC);

    @Mock
    private DeliveryTaskRepository taskRepository;

    @Mock
    private AppointmentRepository appointmentRepository;

    @Mock
    private CalendarClient calendarClient;

    @Mock
    private RoomReservationClient roomReservationClient;

    @Mock
    private AppointmentEmailSender emailSender;

    @Mock
    private TransactionTemplate transactionTemplate;

    private SimpleMeterRegistry meterRegistry;
    private DeliveryServiceImpl processor;

    @BeforeEach
    void setUp() {

        meterRegistry = new SimpleMeterRegistry();
        DeliveryProperties properties = new DeliveryProperties(
                true, 500, 10, Duration.ofSeconds(30), 3, Duration.ofSeconds(2), Duration.ofSeconds(60));
        processor = new DeliveryServiceImpl(
                taskRepository,
                appointmentRepository,
                calendarClient,
                roomReservationClient,
                emailSender,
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

        lenient().doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(mock(TransactionStatus.class));

            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
    }

    @Test
    void schedulesRetryWithBackoffOnTransientFailure() {

        UUID appointmentId = UUID.randomUUID();
        UUID token = UUID.randomUUID();
        DeliveryTaskItemDTO task = new DeliveryTaskItemDTO(
                1L, appointmentId, DeliveryAction.CALENDAR_UPDATE, DeliveryState.IN_PROGRESS, 1, token);

        when(taskRepository.claimDueTasks(anyInt(), any(), any())).thenReturn(List.of(task), List.of());
        when(appointmentRepository.findAppointmentById(appointmentId)).thenReturn(Optional.of(sampleDetails(appointmentId)));
        doThrow(new ResourceAccessException("timeout")).when(calendarClient).updateDoctorCalendar(any());

        processor.processDueTasks();

        ArgumentCaptor<OffsetDateTime> nextAttemptCaptor = ArgumentCaptor.forClass(OffsetDateTime.class);
        verify(taskRepository).markForRetry(eq(1L), eq(token), nextAttemptCaptor.capture(), any(), any());
        assertThat(nextAttemptCaptor.getValue())
                .isBetween(
                        OffsetDateTime.ofInstant(FIXED_CLOCK.instant().plusSeconds(1), ZoneOffset.UTC),
                        OffsetDateTime.ofInstant(FIXED_CLOCK.instant().plusSeconds(2), ZoneOffset.UTC)
                );
        assertThat(meterRegistry.counter("delivery.failures", "action", "CALENDAR_UPDATE").count()).isEqualTo(1.0);
    }

    @Test
    void marksPermanentFailureOn4xxClientError() {

        UUID appointmentId = UUID.randomUUID();
        UUID token = UUID.randomUUID();
        DeliveryTaskItemDTO task = new DeliveryTaskItemDTO(
                2L, appointmentId, DeliveryAction.ROOM_RESERVE, DeliveryState.IN_PROGRESS, 1, token);

        when(taskRepository.claimDueTasks(anyInt(), any(), any())).thenReturn(List.of(task), List.of());
        when(appointmentRepository.findAppointmentById(appointmentId)).thenReturn(Optional.of(sampleDetails(appointmentId)));
        doThrow(HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "Bad Request", null, null, null))
                .when(roomReservationClient).reserveRoom(any());

        processor.processDueTasks();

        verify(taskRepository).markFailed(eq(2L), eq(token), any(), any());
    }

    @Test
    void marksSucceededWhenExternalCallCompletes() {

        UUID appointmentId = UUID.randomUUID();
        UUID token = UUID.randomUUID();
        DeliveryTaskItemDTO task = new DeliveryTaskItemDTO(
                3L, appointmentId, DeliveryAction.EMAIL_NOTIFY, DeliveryState.IN_PROGRESS, 1, token);

        when(taskRepository.claimDueTasks(anyInt(), any(), any())).thenReturn(List.of(task), List.of());
        when(appointmentRepository.findAppointmentById(appointmentId)).thenReturn(Optional.of(sampleDetails(appointmentId)));
        doNothing().when(emailSender).sendConfirmation(any());
        when(taskRepository.markSucceeded(eq(3L), eq(token), any())).thenReturn(true);

        processor.processDueTasks();

        verify(emailSender).sendConfirmation(any());
        verify(taskRepository).markSucceeded(eq(3L), eq(token), any());
    }

    @Test
    void doesNotLeakEmailAddressInLogsOrLastErrorOnSmtpFailure() {

        UUID appointmentId = UUID.randomUUID();
        UUID token = UUID.randomUUID();
        DeliveryTaskItemDTO task = new DeliveryTaskItemDTO(
                4L, appointmentId, DeliveryAction.EMAIL_NOTIFY, DeliveryState.IN_PROGRESS, 1, token);

        when(taskRepository.claimDueTasks(anyInt(), any(), any())).thenReturn(List.of(task), List.of());
        when(appointmentRepository.findAppointmentById(appointmentId)).thenReturn(Optional.of(sampleDetails(appointmentId)));
        doThrow(new MailSendException("550 5.1.1 <secret-patient@example.pt>: Recipient address rejected"))
                .when(emailSender).sendConfirmation(any());

        Logger logger = (Logger) LoggerFactory.getLogger(DeliveryServiceImpl.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            processor.processDueTasks();
        } finally {
            logger.detachAppender(appender);
        }

        ArgumentCaptor<String> errorCaptor = ArgumentCaptor.forClass(String.class);
        verify(taskRepository).markForRetry(eq(4L), eq(token), any(), errorCaptor.capture(), any());

        String persistedError = errorCaptor.getValue();
        assertThat(persistedError)
                .doesNotContain("secret-patient@example.pt")
                .contains("EMAIL_NOTIFY")
                .contains("SMTP_ERROR")
                .contains("NONE");

        assertThat(appender.list).isNotEmpty();
        assertThat(appender.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .noneMatch(msg -> msg.contains("secret-patient@example.pt"))
                .anySatisfy(msg -> assertThat(msg)
                        .contains("EMAIL_NOTIFY")
                        .contains("SMTP_ERROR")
                        .contains("NONE"));
    }

    @Test
    void handlesExpiredClaimTokenAndMissingAppointmentAndPollingErrors() {

        UUID appointmentId = UUID.randomUUID();
        UUID token = UUID.randomUUID();
        DeliveryTaskItemDTO task1 = new DeliveryTaskItemDTO(
                10L, appointmentId, DeliveryAction.CALENDAR_UPDATE, DeliveryState.IN_PROGRESS, 1, token);
        DeliveryTaskItemDTO task2 = new DeliveryTaskItemDTO(
                11L, appointmentId, DeliveryAction.EMAIL_NOTIFY, DeliveryState.IN_PROGRESS, 1, token);

        when(taskRepository.claimDueTasks(anyInt(), any(), any()))
                .thenReturn(List.of(task1))
                .thenReturn(List.of(task2))
                .thenReturn(null);
        when(appointmentRepository.findAppointmentById(appointmentId))
                .thenReturn(Optional.of(sampleDetails(appointmentId)))
                .thenReturn(Optional.empty());
        when(taskRepository.markSucceeded(eq(10L), eq(token), any())).thenReturn(false);
        when(taskRepository.findOldestUnfinishedAge(any())).thenReturn(Optional.of(Duration.ofSeconds(42)));

        int processed = processor.processDueTasks();

        assertThat(processed).isEqualTo(2);
        verify(taskRepository).markFailed(eq(11L), eq(token), eq("action=EMAIL_NOTIFY category=INTERNAL_ERROR status=NONE"), any());
        assertThat(meterRegistry.get("delivery.oldest.unfinished.age.seconds").gauge().value()).isEqualTo(42.0);

        when(taskRepository.claimDueTasks(anyInt(), any(), any())).thenThrow(new RuntimeException("db down"));
        assertThat(processor.processDueTasks()).isZero();
    }

    @Test
    void handlesHttpServerError408_429AndGenericRestClientResponseErrorAndMaxAttempts() {

        UUID appointmentId = UUID.randomUUID();
        UUID token = UUID.randomUUID();
        DeliveryTaskItemDTO task429 = new DeliveryTaskItemDTO(
                20L, appointmentId, DeliveryAction.CALENDAR_UPDATE, DeliveryState.IN_PROGRESS, 1, token);
        DeliveryTaskItemDTO task408 = new DeliveryTaskItemDTO(
                21L, appointmentId, DeliveryAction.CALENDAR_UPDATE, DeliveryState.IN_PROGRESS, 1, token);
        DeliveryTaskItemDTO task500Max = new DeliveryTaskItemDTO(
                22L, appointmentId, DeliveryAction.EMAIL_NOTIFY, DeliveryState.IN_PROGRESS, 3, token);
        DeliveryTaskItemDTO taskGenericHttp = new DeliveryTaskItemDTO(
                23L, appointmentId, DeliveryAction.ROOM_RESERVE, DeliveryState.IN_PROGRESS, 1, token);

        when(taskRepository.claimDueTasks(anyInt(), any(), any()))
                .thenReturn(List.of(task429), List.of(task408), List.of(task500Max), List.of(taskGenericHttp), List.of());
        when(appointmentRepository.findAppointmentById(appointmentId))
                .thenReturn(Optional.of(sampleDetails(appointmentId)));

        doThrow(HttpClientErrorException.create(HttpStatus.TOO_MANY_REQUESTS, "429", null, null, null))
                .doThrow(HttpClientErrorException.create(HttpStatus.REQUEST_TIMEOUT, "408", null, null, null))
                .when(calendarClient).updateDoctorCalendar(any());
        doThrow(HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "500", null, null, null))
                .when(emailSender).sendConfirmation(any());
        doThrow(new RestClientResponseException("redirect", HttpStatus.FOUND, "Found", null, null, null))
                .when(roomReservationClient).reserveRoom(any());

        int processed = processor.processDueTasks();

        assertThat(processed).isEqualTo(4);
        verify(taskRepository).markForRetry(eq(20L), eq(token), any(), eq("action=CALENDAR_UPDATE category=HTTP_CLIENT_ERROR status=429"), any());
        verify(taskRepository).markForRetry(eq(21L), eq(token), any(), eq("action=CALENDAR_UPDATE category=HTTP_CLIENT_ERROR status=408"), any());
        verify(taskRepository).markFailed(eq(22L), eq(token), eq("action=EMAIL_NOTIFY category=HTTP_SERVER_ERROR status=500"), any());
        verify(taskRepository).markFailed(eq(23L), eq(token), eq("action=ROOM_RESERVE category=HTTP_ERROR status=302"), any());
    }

    @Test
    void computeBackoffCapsAtMaxAndHandlesSubMillisecondBackoff() {

        DeliveryProperties tinyProps = new DeliveryProperties(
                true, 500, 10, Duration.ofSeconds(30), 10, Duration.ofMillis(1), Duration.ofMillis(1));
        DeliveryServiceImpl tinyProcessor = new DeliveryServiceImpl(
                taskRepository, appointmentRepository, calendarClient, roomReservationClient,
                emailSender, transactionTemplate, tinyProps, FIXED_CLOCK, meterRegistry);

        UUID appointmentId = UUID.randomUUID();
        UUID token = UUID.randomUUID();
        DeliveryTaskItemDTO task = new DeliveryTaskItemDTO(
                30L, appointmentId, DeliveryAction.CALENDAR_UPDATE, DeliveryState.IN_PROGRESS, 5, token);

        when(taskRepository.claimDueTasks(anyInt(), any(), any())).thenReturn(List.of(task), List.of());
        when(appointmentRepository.findAppointmentById(appointmentId)).thenReturn(Optional.of(sampleDetails(appointmentId)));
        doThrow(new ResourceAccessException("timeout")).when(calendarClient).updateDoctorCalendar(any());

        tinyProcessor.processDueTasks();

        verify(taskRepository).markForRetry(eq(30L), eq(token), eq(OffsetDateTime.ofInstant(FIXED_CLOCK.instant().plusMillis(1), ZoneOffset.UTC)), any(), any());
    }

    @Test
    void listTasksAndRetryFailedTaskCoverAllPaths() {

        UUID appointmentId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.ofInstant(FIXED_CLOCK.instant(), ZoneOffset.UTC);
        DeliveryTaskViewDTO failedView = new DeliveryTaskViewDTO(
                1L, appointmentId, DeliveryAction.CALENDAR_UPDATE, DeliveryState.FAILED, 3, now, "err", null, now, now);
        DeliveryTaskViewDTO pendingView = new DeliveryTaskViewDTO(
                1L, appointmentId, DeliveryAction.CALENDAR_UPDATE, DeliveryState.PENDING, 0, now, null, null, now, now);

        when(taskRepository.findTasks(appointmentId, DeliveryState.FAILED, 10)).thenReturn(List.of(failedView));
        assertThat(processor.listTasks(appointmentId, DeliveryState.FAILED, 10)).containsExactly(failedView);

        when(taskRepository.findTaskById(99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> processor.retryFailedTask(99L))
                .isInstanceOf(DeliveryTaskNotFoundException.class);

        when(taskRepository.findTaskById(2L)).thenReturn(Optional.of(pendingView));
        assertThatThrownBy(() -> processor.retryFailedTask(2L))
                .isInstanceOf(DeliveryTaskNotRetryableException.class);

        when(taskRepository.findTaskById(1L))
                .thenReturn(Optional.of(failedView))
                .thenReturn(Optional.of(pendingView));
        when(taskRepository.requeueFailedTask(1L, now)).thenReturn(false);
        assertThatThrownBy(() -> processor.retryFailedTask(1L))
                .isInstanceOf(DeliveryTaskNotRetryableException.class);

        when(taskRepository.findTaskById(3L))
                .thenReturn(Optional.of(failedView))
                .thenReturn(Optional.empty());
        when(taskRepository.requeueFailedTask(3L, now)).thenReturn(false);
        assertThatThrownBy(() -> processor.retryFailedTask(3L))
                .isInstanceOf(DeliveryTaskNotFoundException.class);

        when(taskRepository.findTaskById(1L))
                .thenReturn(Optional.of(failedView))
                .thenReturn(Optional.of(pendingView));
        when(taskRepository.requeueFailedTask(1L, now)).thenReturn(true);
        assertThat(processor.retryFailedTask(1L)).isEqualTo(pendingView);
    }

    @Test
    void purgeExpiredRecordsCoversDisabledDeletedZeroAndException() {

        DeliveryProperties disabledProps = new DeliveryProperties(
                true, 500, 10, Duration.ofSeconds(30), 3, Duration.ofSeconds(2), Duration.ofSeconds(60));
        disabledProps.setRetentionEnabled(false);
        DeliveryServiceImpl disabledProcessor = new DeliveryServiceImpl(
                taskRepository, appointmentRepository, calendarClient, roomReservationClient,
                emailSender, transactionTemplate, disabledProps, FIXED_CLOCK, meterRegistry);

        disabledProcessor.purgeExpiredRecords();
        verify(taskRepository, org.mockito.Mockito.never()).deleteSucceededTasksBefore(any(), anyInt());

        when(taskRepository.deleteSucceededTasksBefore(any(), anyInt())).thenReturn(2, 0);
        when(appointmentRepository.deleteBookingRequestsBefore(any(), anyInt())).thenReturn(3, 0);

        processor.purgeExpiredRecords();
        processor.purgeExpiredRecords();

        when(taskRepository.deleteSucceededTasksBefore(any(), anyInt())).thenThrow(new RuntimeException("purge failed"));
        processor.purgeExpiredRecords();
    }

    private AppointmentDetailsDTO sampleDetails(UUID appointmentId) {

        return new AppointmentDetailsDTO(
                appointmentId, "patient-demo", "Maria", "maria@example.pt",
                OffsetDateTime.parse("2026-12-03T09:00:00Z"),
                OffsetDateTime.parse("2026-12-03T09:30:00Z"),
                "CARDIOLOGY", "Cardiology", 3L, "Dr. Beatriz Ferreira", 3L, "ROOM-201"
        );
    }
}
