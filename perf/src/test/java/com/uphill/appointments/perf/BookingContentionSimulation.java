package com.uphill.appointments.perf;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.atOnceUsers;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Verifies database exclusion constraints and connection-pool behavior when many
 * concurrent requests compete for the exact same specialty and time slot.
 */
public class BookingContentionSimulation extends Simulation {

    private static final String TARGET_SLOT = PerfSupport.randomFutureSlotIso();
    private static final String RUN_ID = UUID.randomUUID().toString().substring(0, 8);
    private static final AtomicInteger COUNTER = new AtomicInteger(0);

    private static final Iterator<Map<String, Object>> CONTENTION_FEEDER = Stream.generate(
            (Supplier<Map<String, Object>>) () -> {
                int idx = COUNTER.incrementAndGet();
                return Map.of(
                        "idempotencyKey", "perf-contention-" + RUN_ID + "-" + idx,
                        "patientName", "Patient " + idx,
                        "patientEmail", "patient." + RUN_ID + "." + idx + "@example.pt",
                        "startsAt", TARGET_SLOT
                );
            }
    ).iterator();

    private final ScenarioBuilder contentionScenario = io.gatling.javaapi.core.CoreDsl
            .scenario("Same-Slot Booking Contention")
            .feed(CONTENTION_FEEDER)
            .exec(
                    http("POST /appointments (contention)")
                            .post("/appointments")
                            .basicAuth(PerfSupport.USER_USERNAME, PerfSupport.USER_PASSWORD)
                            .header("Idempotency-Key", "#{idempotencyKey}")
                            .body(StringBody("""
                                    {
                                      "patient": {
                                        "name": "#{patientName}",
                                        "email": "#{patientEmail}"
                                      },
                                      "specialtyCode": "CARDIOLOGY",
                                      "startsAt": "#{startsAt}"
                                    }
                                    """))
                            .check(status().in(201, 409))
            );

    {
        setUp(
                contentionScenario.injectOpen(atOnceUsers(30))
        )
                .protocols(PerfSupport.httpProtocol())
                .assertions(
                        global().failedRequests().count().is(0L)
                );
    }
}
