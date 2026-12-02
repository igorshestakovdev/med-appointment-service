package com.uphill.appointments.perf;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.atOnceUsers;
import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.rampUsers;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Exercises concurrent idempotent retries alongside mixed read/write traffic
 * across multiple specialties and future time slots.
 */
public class IdempotencyAndMixedLoadSimulation extends Simulation {

    private static final List<String> SPECIALTIES = List.of(
            "GENERAL_PRACTICE",
            "CARDIOLOGY",
            "DERMATOLOGY",
            "PEDIATRICS"
    );

    private static final String SHARED_IDEMPOTENCY_KEY = "perf-idemp-" + UUID.randomUUID();
    private static final String SHARED_SLOT = PerfSupport.randomFutureSlotIso();
    private static final String SHARED_EMAIL = "idemp." + UUID.randomUUID().toString().substring(0, 8) + "@example.pt";
    private static final String RUN_ID = UUID.randomUUID().toString().substring(0, 8);
    private static final AtomicInteger COUNTER = new AtomicInteger(0);

    private static final Iterator<Map<String, Object>> BOOKING_FEEDER = Stream.generate(
            (Supplier<Map<String, Object>>) () -> {
                int idx = COUNTER.incrementAndGet();
                String specialty = SPECIALTIES.get(idx % SPECIALTIES.size());
                return Map.of(
                        "idempotencyKey", "perf-mixed-" + RUN_ID + "-" + idx,
                        "patientName", "Mixed Patient " + idx,
                        "patientEmail", "mixed." + RUN_ID + "." + idx + "@example.pt",
                        "specialtyCode", specialty,
                        "startsAt", PerfSupport.randomFutureSlotIso()
                );
            }
    ).iterator();

    private final ScenarioBuilder idempotentRetries = scenario("Concurrent Idempotent Retries")
            .exec(
                    http("POST /appointments (idempotent replay)")
                            .post("/appointments")
                            .basicAuth(PerfSupport.USER_USERNAME, PerfSupport.USER_PASSWORD)
                            .header("Idempotency-Key", SHARED_IDEMPOTENCY_KEY)
                            .body(StringBody("""
                                    {
                                      "patient": {
                                        "name": "Idempotent Patient",
                                        "email": "%s"
                                      },
                                      "specialtyCode": "GENERAL_PRACTICE",
                                      "startsAt": "%s"
                                    }
                                    """.formatted(SHARED_EMAIL, SHARED_SLOT)))
                            .check(status().is(201))
            );

    private final ScenarioBuilder createBookings = scenario("Mixed Specialty Bookings")
            .feed(BOOKING_FEEDER)
            .exec(
                    http("POST /appointments (spread)")
                            .post("/appointments")
                            .basicAuth(PerfSupport.USER_USERNAME, PerfSupport.USER_PASSWORD)
                            .header("Idempotency-Key", "#{idempotencyKey}")
                            .body(StringBody("""
                                    {
                                      "patient": {
                                        "name": "#{patientName}",
                                        "email": "#{patientEmail}"
                                      },
                                      "specialtyCode": "#{specialtyCode}",
                                      "startsAt": "#{startsAt}"
                                    }
                                    """))
                            .check(status().in(201, 409))
            );

    private final ScenarioBuilder listAppointments = scenario("Admin List Appointments")
            .exec(
                    http("GET /appointments")
                            .get("/appointments?page=0&size=20")
                            .basicAuth(PerfSupport.ADMIN_USERNAME, PerfSupport.ADMIN_PASSWORD)
                            .check(status().is(200))
            );

    {
        setUp(
                idempotentRetries.injectOpen(atOnceUsers(15)),
                createBookings.injectOpen(rampUsers(40).during(Duration.ofSeconds(15))),
                listAppointments.injectOpen(constantUsersPerSec(5).during(Duration.ofSeconds(15)))
        )
                .protocols(PerfSupport.httpProtocol())
                .assertions(
                        global().failedRequests().count().is(0L),
                        global().responseTime().percentile3().lt(2000)
                );
    }
}
