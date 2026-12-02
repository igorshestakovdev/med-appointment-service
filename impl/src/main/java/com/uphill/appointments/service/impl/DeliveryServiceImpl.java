package com.uphill.appointments.service.impl;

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
import com.uphill.appointments.service.DeliveryService;
import com.uphill.appointments.service.RoomReservationClient;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.http.HttpStatusCode;
import org.springframework.mail.MailException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

@Slf4j
@Service
public class DeliveryServiceImpl implements DeliveryService {

    private final DeliveryTaskRepository taskRepository;
    private final AppointmentRepository appointmentRepository;
    private final CalendarClient calendarClient;
    private final RoomReservationClient roomReservationClient;
    private final AppointmentEmailSender emailSender;
    private final TransactionTemplate transactionTemplate;
    private final DeliveryProperties properties;
    private final Clock clock;
    private final Map<DeliveryAction, Counter> failureCounters = new EnumMap<>(DeliveryAction.class);
    private final AtomicLong oldestUnfinishedSeconds = new AtomicLong(0);

    public DeliveryServiceImpl(
            DeliveryTaskRepository taskRepository,
            AppointmentRepository appointmentRepository,
            CalendarClient calendarClient,
            RoomReservationClient roomReservationClient,
            AppointmentEmailSender emailSender,
            TransactionTemplate transactionTemplate,
            DeliveryProperties properties,
            Clock clock,
            MeterRegistry meterRegistry
    ) {

        this.taskRepository = taskRepository;
        this.appointmentRepository = appointmentRepository;
        this.calendarClient = calendarClient;
        this.roomReservationClient = roomReservationClient;
        this.emailSender = emailSender;
        this.transactionTemplate = transactionTemplate;
        this.properties = properties;
        this.clock = clock;

        for (DeliveryAction action : DeliveryAction.values()) {
            failureCounters.put(action, Counter.builder("delivery.failures")
                    .tag("action", action.name())
                    .description("Delivery task failures by action")
                    .register(meterRegistry));
        }

        Gauge.builder("delivery.oldest.unfinished.age.seconds", oldestUnfinishedSeconds, AtomicLong::doubleValue)
                .description("Age in seconds of the oldest unfinished delivery task")
                .register(meterRegistry);
    }

    @Override
    public int processDueTasks() {

        OffsetDateTime cycleStart = OffsetDateTime.now(clock);
        int processedCount = 0;
        int maxBatch = properties.getBatchSize();

        try {
            while (processedCount < maxBatch) {
                Optional<DeliveryTaskItemDTO> nextTask = claimNextDueTask(cycleStart);
                if (nextTask.isEmpty()) {
                    break;
                }
                executeTask(nextTask.get());
                processedCount++;
            }

            refreshOldestUnfinishedAge();
        } catch (Exception ex) {
            log.error("Delivery polling cycle failed: {}", ex.getMessage());
        }

        return processedCount;
    }

    @Override
    @Transactional(readOnly = true)
    public List<DeliveryTaskViewDTO> listTasks(UUID appointmentId, DeliveryState state, int limit) {

        return taskRepository.findTasks(appointmentId, state, limit);
    }

    @Override
    @Scheduled(cron = "${app.delivery.retention-cron:0 0 3 * * *}")
    public void purgeExpiredRecords() {

        if (!properties.isRetentionEnabled()) {
            return;
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime taskCutoff = now.minusDays(properties.getTaskRetentionDays());
        OffsetDateTime bookingCutoff = now.minusDays(properties.getBookingRequestRetentionDays());
        int batchSize = properties.getRetentionBatchSize();

        try {
            int deletedTasks = Optional.ofNullable(transactionTemplate.execute(
                    status -> taskRepository.deleteSucceededTasksBefore(taskCutoff, batchSize))).orElse(0);
            int deletedRequests = Optional.ofNullable(transactionTemplate.execute(
                    status -> appointmentRepository.deleteBookingRequestsBefore(bookingCutoff, batchSize))).orElse(0);

            if (deletedTasks > 0 || deletedRequests > 0) {
                log.info("Purged expired outbox records: deliveryTasks={} bookingRequests={}",
                        deletedTasks, deletedRequests);
            }
        } catch (Exception ex) {
            log.error("Outbox retention cleanup failed: {}", ex.getMessage());
        }
    }

    @Override
    @Transactional
    public DeliveryTaskViewDTO retryFailedTask(long taskId) {

        DeliveryTaskViewDTO existing = taskRepository.findTaskById(taskId)
                .orElseThrow(() -> new DeliveryTaskNotFoundException(taskId));

        if (existing.getState() != DeliveryState.FAILED) {
            throw new DeliveryTaskNotRetryableException(taskId, existing.getState());
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        if (!taskRepository.requeueFailedTask(taskId, now)) {
            DeliveryTaskViewDTO current = taskRepository.findTaskById(taskId)
                    .orElseThrow(() -> new DeliveryTaskNotFoundException(taskId));
            throw new DeliveryTaskNotRetryableException(taskId, current.getState());
        }

        log.info("Operator requeued failed delivery task taskId={} action={} appointmentId={}",
                taskId, existing.getAction(), existing.getAppointmentId());

        return taskRepository.findTaskById(taskId)
                .orElseThrow(() -> new DeliveryTaskNotFoundException(taskId));
    }

    private Optional<DeliveryTaskItemDTO> claimNextDueTask(OffsetDateTime cycleStart) {

        List<DeliveryTaskItemDTO> claimed = transactionTemplate.execute(status -> {
            OffsetDateTime leaseExpiresAt = OffsetDateTime.now(clock).plus(properties.getLeaseDuration());
            return taskRepository.claimDueTasks(1, cycleStart, leaseExpiresAt);
        });

        if (claimed == null || claimed.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(claimed.get(0));
    }

    private void executeTask(DeliveryTaskItemDTO task) {

        MDC.put("appointmentId", task.getAppointmentId().toString());

        try {

            AppointmentDetailsDTO details = appointmentRepository.findAppointmentById(task.getAppointmentId())
                    .orElseThrow(() -> new IllegalStateException(
                            "Appointment missing for delivery task: " + task.getAppointmentId()));

            switch (task.getAction()) {
                case CALENDAR_UPDATE -> calendarClient.updateDoctorCalendar(details);
                case ROOM_RESERVE -> roomReservationClient.reserveRoom(details);
                case EMAIL_NOTIFY -> emailSender.sendConfirmation(details);
            }

            OffsetDateTime now = OffsetDateTime.now(clock);

            boolean updated =

                    Boolean.TRUE.equals(
                            transactionTemplate.execute(status -> taskRepository.markSucceeded(task.getId(), task.getClaimToken(), now))
                    );

            if (updated) {
                log.info("Delivery task succeeded action={} attempt={}",
                        task.getAction(), task.getAttemptCount());
            } else {
                log.warn("Skipped completion due to expired claim token action={}", task.getAction());
            }

        } catch (Exception ex) {
            handleFailure(task, ex);
        } finally {
            MDC.remove("appointmentId");
        }
    }

    private void handleFailure(DeliveryTaskItemDTO task, Exception ex) {

        failureCounters.get(task.getAction()).increment();

        boolean transientError = isTransient(ex);
        boolean canRetry = transientError && task.getAttemptCount() < properties.getMaxAttempts();

        OffsetDateTime now = OffsetDateTime.now(clock);
        String errorMessage = formatSanitizedError(task.getAction(), ex);

        if (canRetry) {

            Duration backoff = computeBackoff(task.getAttemptCount());
            OffsetDateTime nextAttemptAt = now.plus(backoff);
            transactionTemplate.executeWithoutResult(status ->
                    taskRepository.markForRetry(task.getId(), task.getClaimToken(), nextAttemptAt, errorMessage, now));
            log.warn("Delivery task scheduled for retry action={} attempt={} nextAttemptAt={} error={}",
                    task.getAction(), task.getAttemptCount(), nextAttemptAt, errorMessage);

        } else {

            transactionTemplate.executeWithoutResult(status ->
                    taskRepository.markFailed(task.getId(), task.getClaimToken(), errorMessage, now));
            if (task.getAction() == DeliveryAction.CALENDAR_UPDATE
                    || task.getAction() == DeliveryAction.ROOM_RESERVE) {
                log.error("Delivery task permanently failed action={} attempt={} error={} "
                        + "(blocks EMAIL_NOTIFY until retried)",
                        task.getAction(), task.getAttemptCount(), errorMessage);
            } else {
                log.error("Delivery task permanently failed action={} attempt={} error={}",
                        task.getAction(), task.getAttemptCount(), errorMessage);
            }
        }
    }

    private String formatSanitizedError(DeliveryAction action, Exception ex) {

        String category;
        String statusCode = "NONE";

        if (ex instanceof HttpClientErrorException clientEx) {
            category = "HTTP_CLIENT_ERROR";
            statusCode = String.valueOf(clientEx.getStatusCode().value());
        } else if (ex instanceof HttpServerErrorException serverEx) {
            category = "HTTP_SERVER_ERROR";
            statusCode = String.valueOf(serverEx.getStatusCode().value());
        } else if (ex instanceof RestClientResponseException responseEx) {
            category = "HTTP_ERROR";
            statusCode = String.valueOf(responseEx.getStatusCode().value());
        } else if (ex instanceof ResourceAccessException) {
            category = "NETWORK_ERROR";
        } else if (ex instanceof MailException) {
            category = "SMTP_ERROR";
        } else {
            category = "INTERNAL_ERROR";
        }

        return "action=" + action.name() + " category=" + category + " status=" + statusCode;
    }

    private boolean isTransient(Exception ex) {

        if (ex instanceof ResourceAccessException
                || ex instanceof HttpServerErrorException
                || ex instanceof MailException) {
            return true;
        }

        if (ex instanceof HttpClientErrorException clientEx) {
            HttpStatusCode status = clientEx.getStatusCode();

            return status.value() == 408 || status.value() == 429;
        }

        return false;
    }

    private Duration computeBackoff(int attemptCount) {

        long multiplier = 1L << Math.min(attemptCount - 1, 16);
        Duration candidate = properties.getInitialBackoff().multipliedBy(multiplier);
        Duration capped = candidate.compareTo(properties.getMaxBackoff()) > 0 ? properties.getMaxBackoff() : candidate;
        long maxMillis = capped.toMillis();
        if (maxMillis <= 1) {
            return capped;
        }
        long half = maxMillis / 2;
        long jitteredMillis = half + ThreadLocalRandom.current().nextLong(Math.max(1, maxMillis - half + 1));
        return Duration.ofMillis(jitteredMillis);
    }

    private void refreshOldestUnfinishedAge() {

        OffsetDateTime now = OffsetDateTime.now(clock);
        long ageSeconds = taskRepository.findOldestUnfinishedAge(now)
                .map(Duration::getSeconds)
                .orElse(0L);
        oldestUnfinishedSeconds.set(ageSeconds);
    }
}
