package com.uphill.appointments;

import static com.uphill.appointments.persistence.jooq.Tables.APPOINTMENT;
import static com.uphill.appointments.persistence.jooq.Tables.BOOKING_REQUEST;
import static com.uphill.appointments.persistence.jooq.Tables.DELIVERY_TASK;
import static com.uphill.appointments.persistence.jooq.Tables.DOCTOR;
import static com.uphill.appointments.persistence.jooq.Tables.PATIENT;
import static com.uphill.appointments.persistence.jooq.Tables.ROOM_SPECIALTY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import com.sun.net.httpserver.HttpServer;
import com.uphill.appointments.dto.model.DeliveryAction;
import com.uphill.appointments.dto.model.DeliveryState;
import com.uphill.appointments.dto.model.DeliveryTaskViewDTO;
import com.uphill.appointments.dto.service.AppointmentResultDTO;
import com.uphill.appointments.dto.service.CreateAppointmentCommandDTO;
import com.uphill.appointments.dto.service.ListAppointmentsResultDTO;
import com.uphill.appointments.exception.IdempotencyConflictException;
import com.uphill.appointments.exception.NoCapacityException;
import com.uphill.appointments.exception.ValidationException;
import com.uphill.appointments.service.BookingService;
import com.uphill.appointments.service.DeliveryService;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase.DatabaseProvider;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = {
        "app.delivery.enabled=false",
        "app.delivery.initial-backoff=10ms",
        "app.delivery.max-backoff=50ms",
        "app.delivery.max-attempts=5",
        "app.delivery.lease-duration=400ms",
        "app.integration.read-timeout=400ms",
        "spring.liquibase.contexts=schema,demo"
})
@ActiveProfiles("demo")
@Import(BookingEndToEndIT.FixedClockConfig.class)
@AutoConfigureEmbeddedDatabase(provider = DatabaseProvider.ZONKY)
class BookingEndToEndIT {

    private static final Instant DEFAULT_TEST_INSTANT = Instant.parse("2026-12-01T10:00:00Z");

    private static GreenMail greenMail;

    private static final Map<String, String> CALENDAR_STORE = new ConcurrentHashMap<>();
    private static final Map<String, String> ROOM_STORE = new ConcurrentHashMap<>();
    private static final AtomicBoolean CALENDAR_UNAVAILABLE = new AtomicBoolean(false);
    private static final AtomicBoolean CALENDAR_BAD_REQUEST = new AtomicBoolean(false);
    private static final AtomicBoolean ROOM_DROP_NEXT_REPLY = new AtomicBoolean(false);
    private static final AtomicLong INTEGRATION_DELAY_MS = new AtomicLong(0);
    private static final AtomicInteger EXTERNAL_CALL_COUNT = new AtomicInteger(0);
    private static final AtomicInteger ROOM_CALL_COUNT = new AtomicInteger(0);
    private static HttpServer stubServer;

    @Autowired
    private BookingService bookingService;

    @Autowired
    private DeliveryService deliveryProcessor;

    @Autowired
    private DSLContext dsl;

    @Autowired
    private MutableClock testClock;

    @DynamicPropertySource
    static void registerDynamicProperties(DynamicPropertyRegistry registry) throws IOException {
        if (stubServer == null) {
            stubServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            stubServer.createContext("/calendar/appointments/", exchange -> {
                EXTERNAL_CALL_COUNT.incrementAndGet();
                long delay = INTEGRATION_DELAY_MS.get();
                if (delay > 0) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (CALENDAR_BAD_REQUEST.get()) {
                    exchange.sendResponseHeaders(400, 0);
                    exchange.close();
                    return;
                }
                if (CALENDAR_UNAVAILABLE.get()) {
                    exchange.sendResponseHeaders(503, 0);
                    exchange.close();
                    return;
                }
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                CALENDAR_STORE.put(exchange.getRequestURI().getPath(), body);
                exchange.sendResponseHeaders(200, 0);
                exchange.close();
            });
            stubServer.createContext("/reservations/", exchange -> {
                EXTERNAL_CALL_COUNT.incrementAndGet();
                ROOM_CALL_COUNT.incrementAndGet();
                long delay = INTEGRATION_DELAY_MS.get();
                if (delay > 0) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                ROOM_STORE.put(exchange.getRequestURI().getPath(), body);
                if (ROOM_DROP_NEXT_REPLY.compareAndSet(true, false)) {
                    // Simulate lost reply after applying reservation by delaying past readTimeout
                    try {
                        Thread.sleep(700);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                exchange.sendResponseHeaders(200, 0);
                exchange.close();
            });
            stubServer.setExecutor(Executors.newCachedThreadPool());
            stubServer.start();
        }
        if (greenMail == null) {
            ServerSetup setup = new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP);
            greenMail = new GreenMail(setup);
            greenMail.start();
        }
        String baseUrl = "http://127.0.0.1:" + stubServer.getAddress().getPort();
        registry.add("app.integration.calendar-base-url", () -> baseUrl);
        registry.add("app.integration.room-base-url", () -> baseUrl);
        registry.add("spring.mail.host", () -> "127.0.0.1");
        registry.add("spring.mail.port", () -> greenMail.getSmtp().getPort());
    }

    @AfterAll
    static void stopStubServer() {
        if (stubServer != null) {
            stubServer.stop(0);
            stubServer = null;
        }
        if (greenMail != null) {
            greenMail.stop();
            greenMail = null;
        }
    }

    @BeforeEach
    void cleanState() throws Exception {
        dsl.deleteFrom(DELIVERY_TASK).execute();
        dsl.deleteFrom(BOOKING_REQUEST).execute();
        dsl.deleteFrom(APPOINTMENT).execute();
        dsl.deleteFrom(PATIENT).execute();
        CALENDAR_STORE.clear();
        ROOM_STORE.clear();
        CALENDAR_UNAVAILABLE.set(false);
        CALENDAR_BAD_REQUEST.set(false);
        ROOM_DROP_NEXT_REPLY.set(false);
        INTEGRATION_DELAY_MS.set(0);
        EXTERNAL_CALL_COUNT.set(0);
        ROOM_CALL_COUNT.set(0);
        testClock.setInstant(DEFAULT_TEST_INSTANT);
        greenMail.purgeEmailFromAllMailboxes();
    }

    @Test
    void createsAppointmentsForTwoPatientsAndPagesDeterministically() {
        OffsetDateTime t1 = OffsetDateTime.parse("2027-03-01T10:00:00Z");
        OffsetDateTime t2 = OffsetDateTime.parse("2027-03-01T11:00:00Z");

        AppointmentResultDTO first = bookingService.createAppointment(
                new CreateAppointmentCommandDTO("patient-a", "idem-a", "Ana", "ana@example.pt", "CARDIOLOGY", t1));
        AppointmentResultDTO second = bookingService.createAppointment(
                new CreateAppointmentCommandDTO("patient-b", "idem-b", "Bruno", "bruno@example.pt", "DERMATOLOGY", t2));

        // Verify assigned doctor practises requested specialty and room supports it
        Long doctorSpecialty = dsl.select(DOCTOR.SPECIALTY_ID)
                .from(DOCTOR)
                .where(DOCTOR.ID.eq(first.getDoctorId()))
                .fetchOne(DOCTOR.SPECIALTY_ID);
        assertThat(doctorSpecialty).isEqualTo(2L);

        boolean roomSupports = dsl.fetchExists(
                dsl.selectOne()
                        .from(ROOM_SPECIALTY)
                        .where(ROOM_SPECIALTY.ROOM_ID.eq(first.getRoomId()))
                        .and(ROOM_SPECIALTY.SPECIALTY_ID.eq(2L))
        );
        assertThat(roomSupports).isTrue();

        ListAppointmentsResultDTO page0 = bookingService.listAppointments(0, 1);
        ListAppointmentsResultDTO page1 = bookingService.listAppointments(1, 1);

        assertThat(page0.getTotalElements()).isEqualTo(2);
        assertThat(page0.getTotalPages()).isEqualTo(2);
        assertThat(page0.getItems()).hasSize(1);
        assertThat(page1.getItems()).hasSize(1);
        assertThat(page0.getItems().get(0).getAppointmentId()).isEqualTo(first.getAppointmentId());
        assertThat(page1.getItems().get(0).getAppointmentId()).isEqualTo(second.getAppointmentId());
    }

    @Test
    void racesSameIdempotencyKeyAndRejectsChangedPayload() throws Exception {
        CreateAppointmentCommandDTO req = new CreateAppointmentCommandDTO(
                "patient-race",
                "same-key",
                "Ana",
                "ana@example.pt",
                "CARDIOLOGY",
                OffsetDateTime.parse("2027-03-02T09:00:00Z")
        );

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<AppointmentResultDTO> f1 = executor.submit(() -> {
                ready.countDown();
                go.await();
                return bookingService.createAppointment(req);
            });
            Future<AppointmentResultDTO> f2 = executor.submit(() -> {
                ready.countDown();
                go.await();
                return bookingService.createAppointment(req);
            });
            ready.await();
            go.countDown();

            AppointmentResultDTO r1 = f1.get();
            AppointmentResultDTO r2 = f2.get();
            assertThat(r1.getAppointmentId()).isEqualTo(r2.getAppointmentId());
        } finally {
            executor.shutdownNow();
        }

        assertThat(dsl.fetchCount(APPOINTMENT)).isEqualTo(1);
        assertThat(dsl.fetchCount(DELIVERY_TASK)).isEqualTo(3);

        CreateAppointmentCommandDTO changedReq = new CreateAppointmentCommandDTO(
                "patient-race",
                "same-key",
                "Ana",
                "ana@example.pt",
                "PEDIATRICS",
                OffsetDateTime.parse("2027-03-02T09:00:00Z")
        );
        assertThatThrownBy(() -> bookingService.createAppointment(changedReq))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void recoversFromCalendarOutageAndLostRoomReplyAndSendsEmail() throws Exception {
        CALENDAR_UNAVAILABLE.set(true);
        ROOM_DROP_NEXT_REPLY.set(true);

        AppointmentResultDTO booked = bookingService.createAppointment(
                new CreateAppointmentCommandDTO(
                        "patient-recovery", "key-rec", "Carlos", "carlos@example.pt",
                        "CARDIOLOGY", OffsetDateTime.parse("2027-07-15T10:00:00Z")
                ));
        UUID id = booked.getAppointmentId();

        // First pass: calendar fails (503), room applies reservation then drops reply (timeout)
        deliveryProcessor.processDueTasks();

        assertThat(ROOM_STORE).containsKey("/reservations/" + id);
        assertThat(CALENDAR_STORE).doesNotContainKey("/calendar/appointments/" + id);
        assertThat(greenMail.getReceivedMessages()).isEmpty();

        String emailStateAfterOutage = dsl.select(DELIVERY_TASK.STATE)
                .from(DELIVERY_TASK)
                .where(DELIVERY_TASK.APPOINTMENT_ID.eq(id))
                .and(DELIVERY_TASK.ACTION.eq(DeliveryAction.EMAIL_NOTIFY.name()))
                .fetchOne(DELIVERY_TASK.STATE);
        assertThat(emailStateAfterOutage).isEqualTo(DeliveryState.PENDING.name());

        // Restore calendar and allow backoff window to pass
        CALENDAR_UNAVAILABLE.set(false);
        testClock.setInstant(testClock.instant().plusMillis(60));
        Thread.sleep(60);

        // Pass 2: room retry succeeds (idempotent PUT leaves 1 entry) + calendar succeeds
        deliveryProcessor.processDueTasks();
        assertThat(ROOM_STORE).hasSize(1);
        assertThat(CALENDAR_STORE).containsKey("/calendar/appointments/" + id);

        // Pass 3: email task is now eligible and sends confirmation
        deliveryProcessor.processDueTasks();

        MimeMessage[] emails = greenMail.getReceivedMessages();
        assertThat(emails).hasSize(1);
        assertThat(emails[0].getAllRecipients()[0].toString()).isEqualTo("carlos@example.pt");
        String body = emails[0].getContent().toString();
        assertThat(body)
                .contains(booked.getDoctorName())
                .contains(booked.getRoomCode())
                .contains("2027-07-15 11:00 +01:00");
    }

    @Test
    void rolledBackBookingProducesZeroExternalCalls() {
        OffsetDateTime slot = OffsetDateTime.parse("2027-04-01T10:00:00Z");
        // PEDIATRICS has only 1 seeded doctor (id 6)
        bookingService.createAppointment(
                new CreateAppointmentCommandDTO("p1", "k1", "P1", "p1@example.pt", "PEDIATRICS", slot));

        int callsBeforeConflict = EXTERNAL_CALL_COUNT.get();

        assertThatThrownBy(() -> bookingService.createAppointment(
                new CreateAppointmentCommandDTO("p2", "k2", "P2", "p2@example.pt", "PEDIATRICS", slot)))
                .isInstanceOf(NoCapacityException.class);

        deliveryProcessor.processDueTasks();
        deliveryProcessor.processDueTasks();
        assertThat(EXTERNAL_CALL_COUNT.get()).isEqualTo(callsBeforeConflict + 2);
        assertThat(greenMail.getReceivedMessages()).hasSize(1);
        assertThat(dsl.fetchCount(APPOINTMENT)).isEqualTo(1);
    }

    @Test
    void deliversEachConfirmationToItsOwnBookingRecipientEvenForSameAccount() throws Exception {
        OffsetDateTime t1 = OffsetDateTime.parse("2027-05-01T10:00:00Z");
        OffsetDateTime t2 = OffsetDateTime.parse("2027-05-01T11:00:00Z");

        AppointmentResultDTO first = bookingService.createAppointment(
                new CreateAppointmentCommandDTO("shared-account", "idem-1", "Ana Costa", "ana.costa@example.pt", "CARDIOLOGY", t1));
        AppointmentResultDTO second = bookingService.createAppointment(
                new CreateAppointmentCommandDTO("shared-account", "idem-2", "Bruno Dias", "bruno.dias@example.pt", "DERMATOLOGY", t2));

        deliveryProcessor.processDueTasks();

        MimeMessage[] emails = greenMail.getReceivedMessages();
        assertThat(emails).hasSize(2);

        MimeMessage anaEmail = java.util.Arrays.stream(emails)
                .filter(m -> {
                    try {
                        return "ana.costa@example.pt".equals(m.getAllRecipients()[0].toString());
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                })
                .findFirst()
                .orElseThrow();
        MimeMessage brunoEmail = java.util.Arrays.stream(emails)
                .filter(m -> {
                    try {
                        return "bruno.dias@example.pt".equals(m.getAllRecipients()[0].toString());
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                })
                .findFirst()
                .orElseThrow();

        assertThat(anaEmail.getContent().toString())
                .contains("Ana Costa")
                .contains(first.getAppointmentId().toString())
                .doesNotContain(second.getAppointmentId().toString());
        assertThat(brunoEmail.getContent().toString())
                .contains("Bruno Dias")
                .contains(second.getAppointmentId().toString())
                .doesNotContain(first.getAppointmentId().toString());
    }

    @Test
    void twoWorkersWithSlowIntegrationDoNotSendDuplicateEmails() throws Exception {
        INTEGRATION_DELAY_MS.set(220);

        bookingService.createAppointment(new CreateAppointmentCommandDTO(
                "patient-slow-1", "slow-1", "Slow One", "slow1@example.pt",
                "CARDIOLOGY", OffsetDateTime.parse("2027-06-01T10:00:00Z")));
        bookingService.createAppointment(new CreateAppointmentCommandDTO(
                "patient-slow-2", "slow-2", "Slow Two", "slow2@example.pt",
                "DERMATOLOGY", OffsetDateTime.parse("2027-06-01T11:00:00Z")));

        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch startLatch = new CountDownLatch(1);
        long deadline = System.currentTimeMillis() + 10_000;
        Future<Integer> w1 = workers.submit(() -> {
            startLatch.await();
            int total = 0;
            while (greenMail.getReceivedMessages().length < 2 && System.currentTimeMillis() < deadline) {
                int processed = deliveryProcessor.processDueTasks();
                total += processed;
                if (processed == 0) {
                    Thread.sleep(20);
                }
            }
            return total;
        });
        Future<Integer> w2 = workers.submit(() -> {
            startLatch.await();
            int total = 0;
            while (greenMail.getReceivedMessages().length < 2 && System.currentTimeMillis() < deadline) {
                int processed = deliveryProcessor.processDueTasks();
                total += processed;
                if (processed == 0) {
                    Thread.sleep(20);
                }
            }
            return total;
        });

        startLatch.countDown();
        int totalProcessed = w1.get() + w2.get();
        workers.shutdown();

        assertThat(totalProcessed).isGreaterThanOrEqualTo(6);
        assertThat(greenMail.getReceivedMessages()).hasSize(2);
    }

    @Test
    void operatorRetryRecoversFailedTaskWithoutReExecutingSucceededPrerequisites() {
        CALENDAR_BAD_REQUEST.set(true);

        AppointmentResultDTO booked = bookingService.createAppointment(new CreateAppointmentCommandDTO(
                "patient-dlq", "dlq-1", "Eva", "eva@example.pt",
                "CARDIOLOGY", OffsetDateTime.parse("2027-08-01T10:00:00Z")));
        UUID appointmentId = booked.getAppointmentId();

        deliveryProcessor.processDueTasks();

        List<DeliveryTaskViewDTO> tasks = deliveryProcessor.listTasks(appointmentId, null, 100);
        DeliveryTaskViewDTO calendarTask = tasks.stream()
                .filter(t -> t.getAction() == DeliveryAction.CALENDAR_UPDATE)
                .findFirst()
                .orElseThrow();
        DeliveryTaskViewDTO roomTask = tasks.stream()
                .filter(t -> t.getAction() == DeliveryAction.ROOM_RESERVE)
                .findFirst()
                .orElseThrow();
        DeliveryTaskViewDTO emailTask = tasks.stream()
                .filter(t -> t.getAction() == DeliveryAction.EMAIL_NOTIFY)
                .findFirst()
                .orElseThrow();

        assertThat(calendarTask.getState()).isEqualTo(DeliveryState.FAILED);
        assertThat(roomTask.getState()).isEqualTo(DeliveryState.SUCCEEDED);
        assertThat(emailTask.getState()).isEqualTo(DeliveryState.PENDING);
        assertThat(emailTask.getBlockingReason())
                .contains("Blocked by FAILED prerequisite(s)")
                .contains("CALENDAR_UPDATE");
        assertThat(greenMail.getReceivedMessages()).isEmpty();
        assertThat(ROOM_CALL_COUNT.get()).isEqualTo(1);

        // Fix downstream and requeue the failed task
        CALENDAR_BAD_REQUEST.set(false);
        DeliveryTaskViewDTO retried = deliveryProcessor.retryFailedTask(calendarTask.getId());
        assertThat(retried.getState()).isEqualTo(DeliveryState.PENDING);

        deliveryProcessor.processDueTasks();

        assertThat(greenMail.getReceivedMessages()).hasSize(1);
        assertThat(ROOM_CALL_COUNT.get()).isEqualTo(1);
        assertThat(CALENDAR_STORE).containsKey("/calendar/appointments/" + appointmentId);
    }

    @Test
    void idempotencyReplayAndConflictWorkAfterAppointmentStartTime() {
        OffsetDateTime slot = OffsetDateTime.parse("2027-03-01T10:00:00Z");
        CreateAppointmentCommandDTO original = new CreateAppointmentCommandDTO(
                "patient-past", "idem-past", "Joao", "joao@example.pt", "CARDIOLOGY", slot);

        AppointmentResultDTO created = bookingService.createAppointment(original);

        // Advance clock past the appointment start time
        testClock.setInstant(Instant.parse("2027-03-02T10:00:00Z"));

        AppointmentResultDTO replayed = bookingService.createAppointment(original);
        assertThat(replayed.getAppointmentId()).isEqualTo(created.getAppointmentId());

        CreateAppointmentCommandDTO modified = new CreateAppointmentCommandDTO(
                "patient-past", "idem-past", "Joao", "joao@example.pt", "DERMATOLOGY", slot);
        assertThatThrownBy(() -> bookingService.createAppointment(modified))
                .isInstanceOf(IdempotencyConflictException.class);

        CreateAppointmentCommandDTO newPastBooking = new CreateAppointmentCommandDTO(
                "patient-past", "idem-past-new", "Joao", "joao@example.pt", "CARDIOLOGY", slot);
        assertThatThrownBy(() -> bookingService.createAppointment(newPastBooking))
                .isInstanceOf(ValidationException.class);
    }

    @TestConfiguration
    static class FixedClockConfig {

        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(DEFAULT_TEST_INSTANT, ZoneOffset.UTC);
        }
    }

    static class MutableClock extends Clock {

        private final AtomicReference<Instant> current;
        private final ZoneId zone;

        MutableClock(Instant initial, ZoneId zone) {
            this.current = new AtomicReference<>(initial);
            this.zone = zone;
        }

        void setInstant(Instant instant) {
            this.current.set(instant);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(current.get(), zone);
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
