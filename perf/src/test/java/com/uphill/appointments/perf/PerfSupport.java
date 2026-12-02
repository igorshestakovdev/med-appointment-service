package com.uphill.appointments.perf;

import static io.gatling.javaapi.http.HttpDsl.http;

import io.gatling.javaapi.http.HttpProtocolBuilder;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Shared configuration and payload helpers for Gatling load-test simulations.
 */
final class PerfSupport {

    static final String BASE_URL = System.getProperty("baseUrl", "http://localhost:8080");
    static final String USER_USERNAME = System.getProperty("userUsername", "patient-demo");
    static final String USER_PASSWORD = System.getProperty("userPassword", "patient-demo-pass");
    static final String ADMIN_USERNAME = System.getProperty("adminUsername", "admin-demo");
    static final String ADMIN_PASSWORD = System.getProperty("adminPassword", "admin-demo-pass");

    private static final ZoneId LISBON_ZONE = ZoneId.of("Europe/Lisbon");

    private PerfSupport() {
    }

    static HttpProtocolBuilder httpProtocol() {
        return http
                .baseUrl(BASE_URL)
                .acceptHeader("application/json")
                .contentTypeHeader("application/json");
    }

    static String randomFutureSlotIso() {
        long daysAhead = ThreadLocalRandom.current().nextLong(30, 365);
        int hour = ThreadLocalRandom.current().nextInt(9, 17);
        return ZonedDateTime.now(LISBON_ZONE)
                .plusDays(daysAhead)
                .withHour(hour)
                .withMinute(0)
                .withSecond(0)
                .withNano(0)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }
}
