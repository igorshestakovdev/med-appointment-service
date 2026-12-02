package com.uphill.appointments.repository.impl;

import static com.uphill.appointments.persistence.jooq.Tables.DELIVERY_TASK;

import com.uphill.appointments.dto.model.DeliveryAction;
import com.uphill.appointments.dto.model.DeliveryState;
import com.uphill.appointments.dto.model.DeliveryTaskItemDTO;
import com.uphill.appointments.dto.model.DeliveryTaskViewDTO;
import com.uphill.appointments.persistence.jooq.tables.DeliveryTask;
import com.uphill.appointments.persistence.jooq.tables.records.DeliveryTaskRecord;
import com.uphill.appointments.repository.DeliveryTaskRepository;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class DeliveryTaskRepositoryImpl implements DeliveryTaskRepository {

    private static final int MAX_ERROR_LENGTH = 1000;
    private final DSLContext dsl;

    @Override
    public void createInitialTasks(UUID appointmentId, OffsetDateTime now) {

        for (DeliveryAction action : DeliveryAction.values()) {
            dsl.insertInto(DELIVERY_TASK)
                    .set(DELIVERY_TASK.APPOINTMENT_ID, appointmentId)
                    .set(DELIVERY_TASK.ACTION, action.name())
                    .set(DELIVERY_TASK.STATE, DeliveryState.PENDING.name())
                    .set(DELIVERY_TASK.ATTEMPT_COUNT, 0)
                    .set(DELIVERY_TASK.NEXT_ATTEMPT_AT, now)
                    .set(DELIVERY_TASK.CREATED_AT, now)
                    .set(DELIVERY_TASK.UPDATED_AT, now)
                    .execute();
        }
    }

    @Override
    public List<DeliveryTaskItemDTO> claimDueTasks(
            int batchSize,
            OffsetDateTime now,
            OffsetDateTime leaseExpiresAt
    ) {

        DeliveryTask sibling = DELIVERY_TASK.as("sibling");

        var dueRows = dsl.selectFrom(DELIVERY_TASK)
                .where(
                        DELIVERY_TASK.STATE.eq(DeliveryState.PENDING.name())
                                .and(DELIVERY_TASK.NEXT_ATTEMPT_AT.le(now))
                                .or(
                                        DELIVERY_TASK.STATE.eq(DeliveryState.IN_PROGRESS.name())
                                                .and(DELIVERY_TASK.LEASE_EXPIRES_AT.le(now))
                                )
                )
                .and(
                        DELIVERY_TASK.ACTION.ne(DeliveryAction.EMAIL_NOTIFY.name())
                                .orNotExists(
                                        DSL.selectOne()
                                                .from(sibling)
                                                .where(sibling.APPOINTMENT_ID.eq(DELIVERY_TASK.APPOINTMENT_ID))
                                                .and(sibling.ACTION.in(
                                                        DeliveryAction.CALENDAR_UPDATE.name(),
                                                        DeliveryAction.ROOM_RESERVE.name()
                                                ))
                                                .and(sibling.STATE.ne(DeliveryState.SUCCEEDED.name()))
                                )
                )
                .orderBy(DELIVERY_TASK.NEXT_ATTEMPT_AT.asc(), DELIVERY_TASK.ID.asc())
                .limit(batchSize)
                .forUpdate()
                .skipLocked()
                .fetch();

        List<DeliveryTaskItemDTO> claimed = new ArrayList<>(dueRows.size());

        for (var row : dueRows) {
            UUID claimToken = UUID.randomUUID();
            int nextAttempt = row.getAttemptCount() + 1;

            dsl.update(DELIVERY_TASK)
                    .set(DELIVERY_TASK.STATE, DeliveryState.IN_PROGRESS.name())
                    .set(DELIVERY_TASK.CLAIM_TOKEN, claimToken)
                    .set(DELIVERY_TASK.LEASE_EXPIRES_AT, leaseExpiresAt)
                    .set(DELIVERY_TASK.ATTEMPT_COUNT, nextAttempt)
                    .set(DELIVERY_TASK.UPDATED_AT, now)
                    .where(DELIVERY_TASK.ID.eq(row.getId()))
                    .execute();

            claimed.add(new DeliveryTaskItemDTO(
                    row.getId(),
                    row.getAppointmentId(),
                    DeliveryAction.valueOf(row.getAction()),
                    DeliveryState.IN_PROGRESS,
                    nextAttempt,
                    claimToken
            ));
        }

        return claimed;
    }

    @Override
    public boolean markSucceeded(long taskId, UUID claimToken, OffsetDateTime now) {

        int updated = dsl.update(DELIVERY_TASK)
                .set(DELIVERY_TASK.STATE, DeliveryState.SUCCEEDED.name())
                .set(DELIVERY_TASK.CLAIM_TOKEN, (UUID) null)
                .set(DELIVERY_TASK.LEASE_EXPIRES_AT, (OffsetDateTime) null)
                .set(DELIVERY_TASK.LAST_ERROR, (String) null)
                .set(DELIVERY_TASK.UPDATED_AT, now)
                .where(DELIVERY_TASK.ID.eq(taskId))
                .and(DELIVERY_TASK.CLAIM_TOKEN.eq(claimToken))
                .execute();

        return updated > 0;
    }

    @Override
    public boolean markForRetry(
            long taskId,
            UUID claimToken,
            OffsetDateTime nextAttemptAt,
            String errorMessage,
            OffsetDateTime now
    ) {

        int updated = dsl.update(DELIVERY_TASK)
                .set(DELIVERY_TASK.STATE, DeliveryState.PENDING.name())
                .set(DELIVERY_TASK.CLAIM_TOKEN, (UUID) null)
                .set(DELIVERY_TASK.LEASE_EXPIRES_AT, (OffsetDateTime) null)
                .set(DELIVERY_TASK.NEXT_ATTEMPT_AT, nextAttemptAt)
                .set(DELIVERY_TASK.LAST_ERROR, truncateError(errorMessage))
                .set(DELIVERY_TASK.UPDATED_AT, now)
                .where(DELIVERY_TASK.ID.eq(taskId))
                .and(DELIVERY_TASK.CLAIM_TOKEN.eq(claimToken))
                .execute();

        return updated > 0;
    }

    @Override
    public boolean markFailed(long taskId, UUID claimToken, String errorMessage, OffsetDateTime now) {

        int updated = dsl.update(DELIVERY_TASK)
                .set(DELIVERY_TASK.STATE, DeliveryState.FAILED.name())
                .set(DELIVERY_TASK.CLAIM_TOKEN, (UUID) null)
                .set(DELIVERY_TASK.LEASE_EXPIRES_AT, (OffsetDateTime) null)
                .set(DELIVERY_TASK.LAST_ERROR, truncateError(errorMessage))
                .set(DELIVERY_TASK.UPDATED_AT, now)
                .where(DELIVERY_TASK.ID.eq(taskId))
                .and(DELIVERY_TASK.CLAIM_TOKEN.eq(claimToken))
                .execute();

        return updated > 0;
    }

    @Override
    public Optional<Duration> findOldestUnfinishedAge(OffsetDateTime now) {

        OffsetDateTime oldest = dsl.select(DSL.min(DELIVERY_TASK.CREATED_AT))
                .from(DELIVERY_TASK)
                .where(DELIVERY_TASK.STATE.in(
                        DeliveryState.PENDING.name(),
                        DeliveryState.IN_PROGRESS.name()
                ))
                .fetchOne(0, OffsetDateTime.class);

        if (oldest == null) {
            return Optional.empty();
        }

        Duration age = Duration.between(oldest.toInstant(), now.toInstant());

        return Optional.of(age.isNegative() ? Duration.ZERO : age);
    }

    @Override
    public List<DeliveryTaskViewDTO> findTasks(UUID appointmentId, DeliveryState state, int limit) {

        List<Condition> conditions = new ArrayList<>();
        if (appointmentId != null) {
            conditions.add(DELIVERY_TASK.APPOINTMENT_ID.eq(appointmentId));
        }
        if (state != null) {
            conditions.add(DELIVERY_TASK.STATE.eq(state.name()));
        }

        List<DeliveryTaskRecord> rows = dsl.selectFrom(DELIVERY_TASK)
                .where(conditions)
                .orderBy(DELIVERY_TASK.CREATED_AT.asc(), DELIVERY_TASK.ID.asc())
                .limit(limit)
                .fetch();

        return toViewsWithBlockingReasons(rows);
    }

    @Override
    public Optional<DeliveryTaskViewDTO> findTaskById(long taskId) {

        DeliveryTaskRecord row = dsl.selectFrom(DELIVERY_TASK)
                .where(DELIVERY_TASK.ID.eq(taskId))
                .fetchOne();

        if (row == null) {
            return Optional.empty();
        }

        return Optional.of(toViewsWithBlockingReasons(List.of(row)).get(0));
    }

    @Override
    public boolean requeueFailedTask(long taskId, OffsetDateTime now) {

        int updated = dsl.update(DELIVERY_TASK)
                .set(DELIVERY_TASK.STATE, DeliveryState.PENDING.name())
                .set(DELIVERY_TASK.ATTEMPT_COUNT, 0)
                .set(DELIVERY_TASK.NEXT_ATTEMPT_AT, now)
                .set(DELIVERY_TASK.CLAIM_TOKEN, (UUID) null)
                .set(DELIVERY_TASK.LEASE_EXPIRES_AT, (OffsetDateTime) null)
                .set(DELIVERY_TASK.LAST_ERROR, (String) null)
                .set(DELIVERY_TASK.UPDATED_AT, now)
                .where(DELIVERY_TASK.ID.eq(taskId))
                .and(DELIVERY_TASK.STATE.eq(DeliveryState.FAILED.name()))
                .execute();

        return updated > 0;
    }

    @Override
    public int deleteSucceededTasksBefore(OffsetDateTime cutoff, int batchSize) {

        var targetIds = dsl.select(DELIVERY_TASK.ID)
                .from(DELIVERY_TASK)
                .where(DELIVERY_TASK.STATE.eq(DeliveryState.SUCCEEDED.name()))
                .and(DELIVERY_TASK.UPDATED_AT.lt(cutoff))
                .orderBy(DELIVERY_TASK.UPDATED_AT.asc(), DELIVERY_TASK.ID.asc())
                .limit(batchSize);

        return dsl.deleteFrom(DELIVERY_TASK)
                .where(DELIVERY_TASK.ID.in(targetIds))
                .execute();
    }

    private List<DeliveryTaskViewDTO> toViewsWithBlockingReasons(List<DeliveryTaskRecord> rows) {

        if (rows.isEmpty()) {
            return List.of();
        }

        Set<UUID> pendingEmailAppointments = rows.stream()
                .filter(r -> DeliveryAction.EMAIL_NOTIFY.name().equals(r.getAction())
                        && DeliveryState.PENDING.name().equals(r.getState()))
                .map(DeliveryTaskRecord::getAppointmentId)
                .collect(Collectors.toSet());

        Map<UUID, List<DeliveryTaskRecord>> incompletePrereqsByAppointment = pendingEmailAppointments.isEmpty()
                ? Map.of()
                : dsl.selectFrom(DELIVERY_TASK)
                        .where(DELIVERY_TASK.APPOINTMENT_ID.in(pendingEmailAppointments))
                        .and(DELIVERY_TASK.ACTION.in(
                                DeliveryAction.CALENDAR_UPDATE.name(),
                                DeliveryAction.ROOM_RESERVE.name()
                        ))
                        .and(DELIVERY_TASK.STATE.ne(DeliveryState.SUCCEEDED.name()))
                        .orderBy(DELIVERY_TASK.ID.asc())
                        .fetch()
                        .stream()
                        .collect(Collectors.groupingBy(DeliveryTaskRecord::getAppointmentId));

        List<DeliveryTaskViewDTO> views = new ArrayList<>(rows.size());
        for (DeliveryTaskRecord row : rows) {
            String blockingReason = resolveBlockingReason(row, incompletePrereqsByAppointment);
            views.add(new DeliveryTaskViewDTO(
                    row.getId(),
                    row.getAppointmentId(),
                    DeliveryAction.valueOf(row.getAction()),
                    DeliveryState.valueOf(row.getState()),
                    row.getAttemptCount(),
                    row.getNextAttemptAt(),
                    row.getLastError(),
                    blockingReason,
                    row.getCreatedAt(),
                    row.getUpdatedAt()
            ));
        }

        return views;
    }

    private String resolveBlockingReason(
            DeliveryTaskRecord row,
            Map<UUID, List<DeliveryTaskRecord>> incompletePrereqsByAppointment
    ) {

        if (!DeliveryAction.EMAIL_NOTIFY.name().equals(row.getAction())
                || !DeliveryState.PENDING.name().equals(row.getState())) {
            return null;
        }

        List<DeliveryTaskRecord> incomplete = incompletePrereqsByAppointment.get(row.getAppointmentId());
        if (incomplete == null || incomplete.isEmpty()) {
            return null;
        }

        List<DeliveryTaskRecord> failed = incomplete.stream()
                .filter(p -> DeliveryState.FAILED.name().equals(p.getState()))
                .toList();

        if (!failed.isEmpty()) {
            String details = failed.stream()
                    .map(p -> p.getAction() + " (taskId=" + p.getId() + ")")
                    .collect(Collectors.joining(", "));
            return "Blocked by FAILED prerequisite(s): " + details;
        }

        String details = incomplete.stream()
                .map(p -> p.getAction() + " (" + p.getState() + ")")
                .collect(Collectors.joining(", "));
        return "Waiting for prerequisite(s): " + details;
    }

    private String truncateError(String errorMessage) {

        if (errorMessage == null) {
            return null;
        }

        return errorMessage.length() <= MAX_ERROR_LENGTH
                ? errorMessage
                : errorMessage.substring(0, MAX_ERROR_LENGTH);
    }
}
