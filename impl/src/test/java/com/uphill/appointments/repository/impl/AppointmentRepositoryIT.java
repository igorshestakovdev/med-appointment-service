package com.uphill.appointments.repository.impl;

import static com.uphill.appointments.persistence.jooq.Tables.APPOINTMENT;
import static com.uphill.appointments.persistence.jooq.Tables.BOOKING_REQUEST;
import static com.uphill.appointments.persistence.jooq.Tables.DOCTOR;
import static com.uphill.appointments.persistence.jooq.Tables.PATIENT;
import static com.uphill.appointments.persistence.jooq.Tables.ROOM;
import static com.uphill.appointments.persistence.jooq.Tables.ROOM_SPECIALTY;
import static com.uphill.appointments.persistence.jooq.Tables.SPECIALTY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.uphill.appointments.config.AppConfig;
import com.uphill.appointments.dto.model.BookingClaimResultDTO;
import com.uphill.appointments.dto.model.PagedAppointmentsDTO;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase.DatabaseProvider;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jooq.JooqAutoConfiguration;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@JdbcTest
@AutoConfigureEmbeddedDatabase(provider = DatabaseProvider.ZONKY)
@ImportAutoConfiguration({LiquibaseAutoConfiguration.class, JooqAutoConfiguration.class})
@Import({AppointmentRepositoryImpl.class, AppConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
        "spring.liquibase.change-log=classpath:db/changelog/db.changelog-master.yaml",
        "spring.liquibase.contexts=schema"
})
class AppointmentRepositoryIT {

    @Autowired
    private DSLContext dsl;

    @Autowired
    private AppointmentRepositoryImpl repository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private Long specialtyId;
    private Long otherSpecialtyId;
    private Long doctor1Id;
    private Long doctor2Id;
    private Long room1Id;
    private Long incompatibleRoomId;
    private Long patient1Id;
    private Long patient2Id;

    @BeforeEach
    void resetDatabase() {
        dsl.deleteFrom(BOOKING_REQUEST).execute();
        dsl.deleteFrom(APPOINTMENT).execute();
        dsl.deleteFrom(ROOM_SPECIALTY).execute();
        dsl.deleteFrom(DOCTOR).execute();
        dsl.deleteFrom(ROOM).execute();
        dsl.deleteFrom(SPECIALTY).execute();
        dsl.deleteFrom(PATIENT).execute();

        specialtyId = dsl.insertInto(SPECIALTY)
                .set(SPECIALTY.CODE, "CARDIOLOGY")
                .set(SPECIALTY.NAME, "Cardiology")
                .set(SPECIALTY.DURATION_MINUTES, 30)
                .returningResult(SPECIALTY.ID)
                .fetchOne(SPECIALTY.ID);

        otherSpecialtyId = dsl.insertInto(SPECIALTY)
                .set(SPECIALTY.CODE, "DERMATOLOGY")
                .set(SPECIALTY.NAME, "Dermatology")
                .set(SPECIALTY.DURATION_MINUTES, 20)
                .returningResult(SPECIALTY.ID)
                .fetchOne(SPECIALTY.ID);

        doctor1Id = dsl.insertInto(DOCTOR)
                .set(DOCTOR.NAME, "Dr. One")
                .set(DOCTOR.SPECIALTY_ID, specialtyId)
                .returningResult(DOCTOR.ID)
                .fetchOne(DOCTOR.ID);

        doctor2Id = dsl.insertInto(DOCTOR)
                .set(DOCTOR.NAME, "Dr. Two")
                .set(DOCTOR.SPECIALTY_ID, specialtyId)
                .returningResult(DOCTOR.ID)
                .fetchOne(DOCTOR.ID);

        room1Id = dsl.insertInto(ROOM)
                .set(ROOM.CODE, "ROOM-C1")
                .returningResult(ROOM.ID)
                .fetchOne(ROOM.ID);

        incompatibleRoomId = dsl.insertInto(ROOM)
                .set(ROOM.CODE, "ROOM-D1")
                .returningResult(ROOM.ID)
                .fetchOne(ROOM.ID);

        dsl.insertInto(ROOM_SPECIALTY)
                .set(ROOM_SPECIALTY.ROOM_ID, room1Id)
                .set(ROOM_SPECIALTY.SPECIALTY_ID, specialtyId)
                .execute();

        dsl.insertInto(ROOM_SPECIALTY)
                .set(ROOM_SPECIALTY.ROOM_ID, incompatibleRoomId)
                .set(ROOM_SPECIALTY.SPECIALTY_ID, otherSpecialtyId)
                .execute();

        patient1Id = repository.upsertPatient("p1", "Patient One", "p1@example.pt");
        patient2Id = repository.upsertPatient("p2", "Patient Two", "p2@example.pt");
    }

    @Test
    void concurrentOverlapOnLastDoctorAllowsOneAndRejectsOtherWithExclusion() throws Exception {
        OffsetDateTime start = OffsetDateTime.parse("2027-02-01T09:00:00Z");
        OffsetDateTime end = OffsetDateTime.parse("2027-02-01T09:30:00Z");

        // Add a second compatible room so only the doctor is contended
        Long room2Id = dsl.insertInto(ROOM)
                .set(ROOM.CODE, "ROOM-C2")
                .returningResult(ROOM.ID)
                .fetchOne(ROOM.ID);
        dsl.insertInto(ROOM_SPECIALTY)
                .set(ROOM_SPECIALTY.ROOM_ID, room2Id)
                .set(ROOM_SPECIALTY.SPECIALTY_ID, specialtyId)
                .execute();

        List<Boolean> results = runSynchronized(
                () -> tryInsertInTx(patient1Id, doctor1Id, room1Id, start, end),
                () -> tryInsertInTx(patient2Id, doctor1Id, room2Id, start.plusMinutes(10), end.plusMinutes(10))
        );

        assertThat(results).containsExactlyInAnyOrder(true, false);
    }

    @Test
    void concurrentOverlapOnLastCompatibleRoomAllowsOneWhileIncompatibleRoomStaysFree() throws Exception {
        OffsetDateTime start = OffsetDateTime.parse("2027-02-01T10:00:00Z");
        OffsetDateTime end = OffsetDateTime.parse("2027-02-01T10:30:00Z");

        // Verify incompatibleRoomId is not returned for CARDIOLOGY
        assertThat(repository.findAvailableRoom(specialtyId, start, end))
                .get()
                .extracting(r -> r.getId())
                .isEqualTo(room1Id);

        List<Boolean> results = runSynchronized(
                () -> tryInsertInTx(patient1Id, doctor1Id, room1Id, start, end),
                () -> tryInsertInTx(patient2Id, doctor2Id, room1Id, start.plusMinutes(15), end.plusMinutes(15))
        );

        assertThat(results).containsExactlyInAnyOrder(true, false);
    }

    @Test
    void adjacentHalfOpenIntervalsSucceedForSameDoctorAndRoom() {
        OffsetDateTime firstStart = OffsetDateTime.parse("2027-02-01T09:00:00Z");
        OffsetDateTime firstEnd = OffsetDateTime.parse("2027-02-01T09:30:00Z");
        OffsetDateTime secondStart = OffsetDateTime.parse("2027-02-01T09:30:00Z");
        OffsetDateTime secondEnd = OffsetDateTime.parse("2027-02-01T10:00:00Z");

        assertThat(tryInsertInTx(patient1Id, doctor1Id, room1Id, firstStart, firstEnd)).isTrue();
        assertThat(tryInsertInTx(patient2Id, doctor1Id, room1Id, secondStart, secondEnd)).isTrue();
    }

    @Test
    void twoEligiblePairsAllowBothConcurrentBookingsToSucceed() throws Exception {
        Long room2Id = dsl.insertInto(ROOM)
                .set(ROOM.CODE, "ROOM-C2")
                .returningResult(ROOM.ID)
                .fetchOne(ROOM.ID);
        dsl.insertInto(ROOM_SPECIALTY)
                .set(ROOM_SPECIALTY.ROOM_ID, room2Id)
                .set(ROOM_SPECIALTY.SPECIALTY_ID, specialtyId)
                .execute();

        OffsetDateTime start = OffsetDateTime.parse("2027-02-01T11:00:00Z");
        OffsetDateTime end = OffsetDateTime.parse("2027-02-01T11:30:00Z");

        List<Boolean> results = runSynchronized(
                () -> tryInsertInTx(patient1Id, doctor1Id, room1Id, start, end),
                () -> tryInsertInTx(patient2Id, doctor2Id, room2Id, start, end)
        );

        assertThat(results).containsExactly(true, true);
    }

    @Test
    void idempotencyClaimLinkAndRetentionWorkAsExpected() {
        BookingClaimResultDTO first = repository.claimIdempotencyKey("p1", "idem-1", "fp-1");
        assertThat(first).isInstanceOf(BookingClaimResultDTO.Claimed.class);
        long requestId = ((BookingClaimResultDTO.Claimed) first).getRequestId();

        assertThat(repository.claimIdempotencyKey("p1", "idem-1", "fp-1"))
                .isInstanceOf(BookingClaimResultDTO.InProgress.class);
        assertThat(repository.claimIdempotencyKey("p1", "idem-1", "fp-other"))
                .isInstanceOf(BookingClaimResultDTO.FingerprintMismatch.class);

        UUID apptId = UUID.randomUUID();
        OffsetDateTime start = OffsetDateTime.parse("2027-02-01T12:00:00Z");
        OffsetDateTime end = start.plusMinutes(30);
        repository.insertAppointment(
                apptId, patient1Id, "Patient One", "p1@example.pt",
                doctor1Id, "Dr. One", room1Id, "ROOM-C1", "CARDIOLOGY", "Cardiology", start, end);
        repository.linkBookingRequest(requestId, apptId);

        BookingClaimResultDTO replay = repository.claimIdempotencyKey("p1", "idem-1", "fp-1");
        assertThat(replay).isInstanceOf(BookingClaimResultDTO.Replay.class);
        assertThat(((BookingClaimResultDTO.Replay) replay).getAppointmentId()).isEqualTo(apptId);

        assertThatThrownBy(() -> repository.linkBookingRequest(-999L, apptId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Expected 1 booking_request row updated");

        // Backdate created_at for retention cleanup test
        OffsetDateTime oldTime = OffsetDateTime.parse("2020-01-01T00:00:00Z");
        dsl.update(BOOKING_REQUEST)
                .set(BOOKING_REQUEST.CREATED_AT, oldTime)
                .where(BOOKING_REQUEST.ID.eq(requestId))
                .execute();

        int deleted = repository.deleteBookingRequestsBefore(OffsetDateTime.parse("2025-01-01T00:00:00Z"), 10);
        assertThat(deleted).isEqualTo(1);
    }

    @Test
    void queriesAndUpsertPatientCoverFoundAndEmptyBranches() {
        assertThat(repository.findSpecialtyByCode("CARDIOLOGY")).isPresent();
        assertThat(repository.findSpecialtyByCode("UNKNOWN")).isEmpty();

        OffsetDateTime start = OffsetDateTime.parse("2027-02-02T09:00:00Z");
        OffsetDateTime end = start.plusMinutes(30);

        assertThat(repository.findAvailableDoctor(specialtyId, start, end)).isPresent();
        assertThat(repository.findAvailableDoctor(-1L, start, end)).isEmpty();
        assertThat(repository.findAvailableRoom(-1L, start, end)).isEmpty();

        long updatedPatientId = repository.upsertPatient("p1", "Updated Name", "updated@example.pt");
        assertThat(updatedPatientId).isEqualTo(patient1Id);

        UUID apptId = UUID.randomUUID();
        repository.insertAppointment(
                apptId, patient1Id, "Updated Name", "updated@example.pt",
                doctor1Id, "Dr. One", room1Id, "ROOM-C1", "CARDIOLOGY", "Cardiology", start, end);

        assertThat(repository.findAppointmentById(apptId)).isPresent();
        assertThat(repository.findAppointmentById(UUID.randomUUID())).isEmpty();

        PagedAppointmentsDTO page = repository.listAppointments(0, 10);
        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getItems()).hasSize(1);
        assertThat(page.getItems().get(0).getPatientName()).isEqualTo("Updated Name");
    }

    private boolean tryInsertInTx(
            long patientId,
            long doctorId,
            long roomId,
            OffsetDateTime start,
            OffsetDateTime end
    ) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        try {
            tx.executeWithoutResult(status ->
                    repository.insertAppointment(
                            UUID.randomUUID(), patientId, "Patient", "patient@example.pt",
                            doctorId, "Dr. Test", roomId, "ROOM-TEST", "CARDIOLOGY", "Cardiology", start, end));
            return true;
        } catch (DataAccessException ex) {
            assertThat(isExclusionOrDeadlock(ex)).isTrue();
            return false;
        }
    }

    private boolean isExclusionOrDeadlock(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof SQLException sqlEx
                    && ("23P01".equals(sqlEx.getSQLState()) || "40P01".equals(sqlEx.getSQLState()))) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private List<Boolean> runSynchronized(Callable<Boolean> task1, Callable<Boolean> task2) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<Boolean> f1 = executor.submit(() -> {
                ready.countDown();
                go.await();
                return task1.call();
            });
            Future<Boolean> f2 = executor.submit(() -> {
                ready.countDown();
                go.await();
                return task2.call();
            });
            ready.await();
            go.countDown();
            return List.of(f1.get(), f2.get());
        } finally {
            executor.shutdownNow();
        }
    }
}
