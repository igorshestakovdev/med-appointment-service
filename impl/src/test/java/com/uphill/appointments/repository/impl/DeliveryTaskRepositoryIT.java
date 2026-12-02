package com.uphill.appointments.repository.impl;

import static com.uphill.appointments.persistence.jooq.Tables.APPOINTMENT;
import static com.uphill.appointments.persistence.jooq.Tables.DELIVERY_TASK;
import static com.uphill.appointments.persistence.jooq.Tables.DOCTOR;
import static com.uphill.appointments.persistence.jooq.Tables.PATIENT;
import static com.uphill.appointments.persistence.jooq.Tables.ROOM;
import static com.uphill.appointments.persistence.jooq.Tables.ROOM_SPECIALTY;
import static com.uphill.appointments.persistence.jooq.Tables.SPECIALTY;
import static org.assertj.core.api.Assertions.assertThat;

import com.uphill.appointments.config.AppConfig;
import com.uphill.appointments.dto.model.DeliveryAction;
import com.uphill.appointments.dto.model.DeliveryState;
import com.uphill.appointments.dto.model.DeliveryTaskItemDTO;
import com.uphill.appointments.dto.model.DeliveryTaskViewDTO;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase.DatabaseProvider;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jooq.JooqAutoConfiguration;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@JdbcTest
@AutoConfigureEmbeddedDatabase(provider = DatabaseProvider.ZONKY)
@ImportAutoConfiguration({LiquibaseAutoConfiguration.class, JooqAutoConfiguration.class})
@Import({DeliveryTaskRepositoryImpl.class, AppointmentRepositoryImpl.class, AppConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
        "spring.liquibase.change-log=classpath:db/changelog/db.changelog-master.yaml",
        "spring.liquibase.contexts=schema"
})
class DeliveryTaskRepositoryIT {

    @Autowired
    private DSLContext dsl;

    @Autowired
    private DeliveryTaskRepositoryImpl taskRepository;

    @Autowired
    private AppointmentRepositoryImpl appointmentRepository;

    private UUID appointmentId;

    @BeforeEach
    void setUp() {
        dsl.deleteFrom(DELIVERY_TASK).execute();
        dsl.deleteFrom(APPOINTMENT).execute();
        dsl.deleteFrom(ROOM_SPECIALTY).execute();
        dsl.deleteFrom(DOCTOR).execute();
        dsl.deleteFrom(ROOM).execute();
        dsl.deleteFrom(SPECIALTY).execute();
        dsl.deleteFrom(PATIENT).execute();

        Long specId = dsl.insertInto(SPECIALTY)
                .set(SPECIALTY.CODE, "CARDIOLOGY")
                .set(SPECIALTY.NAME, "Cardiology")
                .set(SPECIALTY.DURATION_MINUTES, 30)
                .returningResult(SPECIALTY.ID)
                .fetchOne(SPECIALTY.ID);
        Long docId = dsl.insertInto(DOCTOR)
                .set(DOCTOR.NAME, "Dr. One")
                .set(DOCTOR.SPECIALTY_ID, specId)
                .returningResult(DOCTOR.ID)
                .fetchOne(DOCTOR.ID);
        Long roomId = dsl.insertInto(ROOM)
                .set(ROOM.CODE, "ROOM-1")
                .returningResult(ROOM.ID)
                .fetchOne(ROOM.ID);
        dsl.insertInto(ROOM_SPECIALTY)
                .set(ROOM_SPECIALTY.ROOM_ID, roomId)
                .set(ROOM_SPECIALTY.SPECIALTY_ID, specId)
                .execute();
        long patientId = appointmentRepository.upsertPatient("p1", "Patient One", "p1@example.pt");

        appointmentId = UUID.randomUUID();
        OffsetDateTime start = OffsetDateTime.parse("2027-02-01T09:00:00Z");
        appointmentRepository.insertAppointment(
                appointmentId, patientId, "Patient One", "p1@example.pt",
                docId, "Dr. One", roomId, "ROOM-1", "CARDIOLOGY", "Cardiology", start, start.plusMinutes(30));
    }

    @Test
    void fullOutboxLifecycleOrderingBlockingReasonsAndRetention() {
        OffsetDateTime t0 = OffsetDateTime.parse("2027-01-01T10:00:00Z");

        // Empty table cases
        assertThat(taskRepository.findOldestUnfinishedAge(t0)).isEmpty();
        assertThat(taskRepository.findTasks(null, null, 10)).isEmpty();
        assertThat(taskRepository.findTaskById(-1L)).isEmpty();

        taskRepository.createInitialTasks(appointmentId, t0);

        // Negative age clamped to ZERO when now < created_at
        assertThat(taskRepository.findOldestUnfinishedAge(t0.minusMinutes(5))).contains(Duration.ZERO);
        // Positive age when now > created_at
        assertThat(taskRepository.findOldestUnfinishedAge(t0.plusSeconds(45))).contains(Duration.ofSeconds(45));

        // EMAIL_NOTIFY is waiting for prerequisites
        List<DeliveryTaskViewDTO> pendingViews = taskRepository.findTasks(appointmentId, DeliveryState.PENDING, 10);
        assertThat(pendingViews).hasSize(3);
        DeliveryTaskViewDTO emailPending = pendingViews.stream()
                .filter(v -> v.getAction() == DeliveryAction.EMAIL_NOTIFY)
                .findFirst().orElseThrow();
        assertThat(emailPending.getBlockingReason()).startsWith("Waiting for prerequisite(s):");

        // Claim due tasks: EMAIL_NOTIFY must NOT be claimed yet
        List<DeliveryTaskItemDTO> claimed = taskRepository.claimDueTasks(10, t0, t0.plusSeconds(30));
        assertThat(claimed).hasSize(2);
        assertThat(claimed).extracting(DeliveryTaskItemDTO::getAction)
                .containsExactlyInAnyOrder(DeliveryAction.CALENDAR_UPDATE, DeliveryAction.ROOM_RESERVE);

        DeliveryTaskItemDTO calTask = claimed.stream()
                .filter(t -> t.getAction() == DeliveryAction.CALENDAR_UPDATE).findFirst().orElseThrow();
        DeliveryTaskItemDTO roomTask = claimed.stream()
                .filter(t -> t.getAction() == DeliveryAction.ROOM_RESERVE).findFirst().orElseThrow();

        // Wrong claim token returns false
        UUID wrongToken = UUID.randomUUID();
        assertThat(taskRepository.markSucceeded(calTask.getId(), wrongToken, t0.plusSeconds(1))).isFalse();
        assertThat(taskRepository.markForRetry(calTask.getId(), wrongToken, t0.plusSeconds(5), null, t0.plusSeconds(1))).isFalse();
        assertThat(taskRepository.markFailed(calTask.getId(), wrongToken, "err", t0.plusSeconds(1))).isFalse();

        // Mark calTask for retry with >1000 char error (covers truncateError) and roomTask failed
        String longError = "x".repeat(1200);
        assertThat(taskRepository.markForRetry(calTask.getId(), calTask.getClaimToken(), t0.plusSeconds(5), longError, t0.plusSeconds(1))).isTrue();
        assertThat(taskRepository.markFailed(roomTask.getId(), roomTask.getClaimToken(), longError, t0.plusSeconds(1))).isTrue();

        // EMAIL_NOTIFY now shows "Blocked by FAILED prerequisite(s):"
        DeliveryTaskViewDTO blockedEmail = taskRepository.findTaskById(emailPending.getId()).orElseThrow();
        assertThat(blockedEmail.getBlockingReason()).startsWith("Blocked by FAILED prerequisite(s):");
        assertThat(taskRepository.findTaskById(roomTask.getId()).orElseThrow().getLastError()).hasSize(1000);

        // Requeue failed roomTask; requeueing a non-FAILED task returns false
        assertThat(taskRepository.requeueFailedTask(calTask.getId(), t0.plusSeconds(6))).isFalse();
        assertThat(taskRepository.requeueFailedTask(roomTask.getId(), t0.plusSeconds(6))).isTrue();

        // Claim both prerequisites again and test expired lease recovery
        List<DeliveryTaskItemDTO> claimed2 = taskRepository.claimDueTasks(10, t0.plusSeconds(10), t0.plusSeconds(20));
        assertThat(claimed2).hasSize(2);
        // Reclaim after lease expiry at t0 + 25s
        List<DeliveryTaskItemDTO> reclaimed = taskRepository.claimDueTasks(10, t0.plusSeconds(25), t0.plusSeconds(55));
        assertThat(reclaimed).hasSize(2);

        for (DeliveryTaskItemDTO item : reclaimed) {
            assertThat(taskRepository.markSucceeded(item.getId(), item.getClaimToken(), t0.plusSeconds(26))).isTrue();
        }

        // Now EMAIL_NOTIFY has no blocking reason and can be claimed & succeeded
        DeliveryTaskViewDTO unblockedEmail = taskRepository.findTaskById(emailPending.getId()).orElseThrow();
        assertThat(unblockedEmail.getBlockingReason()).isNull();

        List<DeliveryTaskItemDTO> emailClaimed = taskRepository.claimDueTasks(10, t0.plusSeconds(27), t0.plusSeconds(57));
        assertThat(emailClaimed).hasSize(1);
        assertThat(emailClaimed.get(0).getAction()).isEqualTo(DeliveryAction.EMAIL_NOTIFY);
        assertThat(taskRepository.markSucceeded(emailClaimed.get(0).getId(), emailClaimed.get(0).getClaimToken(), t0.plusSeconds(28))).isTrue();

        // Retention cleanup deletes succeeded tasks before cutoff
        int deleted = taskRepository.deleteSucceededTasksBefore(t0.plusSeconds(30), 10);
        assertThat(deleted).isEqualTo(3);
    }
}
