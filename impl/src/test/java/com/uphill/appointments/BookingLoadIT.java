package com.uphill.appointments;

import static org.assertj.core.api.Assertions.assertThat;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import com.sun.net.httpserver.HttpServer;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase.DatabaseProvider;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Embedded load tests verifying same-slot contention, concurrent idempotency replay,
 * and mixed read/write throughput with p95 latency bounds inside the impl module.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
                "app.delivery.enabled=false"
        }
)
@ActiveProfiles("demo")
@AutoConfigureEmbeddedDatabase(provider = DatabaseProvider.ZONKY)
class BookingLoadIT {

    private static final Pattern APPOINTMENT_ID_PATTERN = Pattern.compile("\"appointmentId\":\"([0-9a-f\\-]+)\"");
    private static final String USER_AUTH = "Basic " + Base64.getEncoder()
            .encodeToString("patient-demo:patient-demo-pass".getBytes());
    private static final String ADMIN_AUTH = "Basic " + Base64.getEncoder()
            .encodeToString("admin-demo:admin-demo-pass".getBytes());

    private static HttpServer stubServer;
    private static GreenMail greenMail;

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void registerExternalServices(DynamicPropertyRegistry registry) throws IOException {
        if (stubServer == null) {
            stubServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            stubServer.createContext("/calendar/appointments/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(200, 0);
                exchange.close();
            });
            stubServer.createContext("/reservations/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(200, 0);
                exchange.close();
            });
            stubServer.setExecutor(Executors.newCachedThreadPool());
            stubServer.start();
        }
        if (greenMail == null) {
            greenMail = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP));
            greenMail.start();
        }

        String baseUrl = "http://127.0.0.1:" + stubServer.getAddress().getPort();
        registry.add("app.integration.calendar-base-url", () -> baseUrl);
        registry.add("app.integration.room-base-url", () -> baseUrl);
        registry.add("spring.mail.host", () -> "127.0.0.1");
        registry.add("spring.mail.port", () -> greenMail.getSmtp().getPort());
    }

    @AfterAll
    static void tearDown() {
        if (stubServer != null) {
            stubServer.stop(0);
            stubServer = null;
        }
        if (greenMail != null) {
            greenMail.stop();
            greenMail = null;
        }
    }

    @Test
    void concurrentSameSlotContentionReturnsOnly201Or409WithZeroServerErrors() throws Exception {
        int threads = 20;
        HttpClient client = HttpClient.newHttpClient();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);

        String slot = "2028-05-01T10:00:00Z";
        AtomicInteger createdCount = new AtomicInteger(0);
        AtomicInteger conflictCount = new AtomicInteger(0);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                String body = """
                        {
                          "patient": { "name": "Load Patient %d", "email": "load%d@example.pt" },
                          "specialtyCode": "CARDIOLOGY",
                          "startsAt": "%s"
                        }
                        """.formatted(idx, idx, slot);
                HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/appointments"))
                        .header("Content-Type", "application/json")
                        .header("Authorization", USER_AUTH)
                        .header("Idempotency-Key", "load-contention-" + UUID.randomUUID())
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();
                ready.countDown();
                go.await();
                HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() == 201) {
                    createdCount.incrementAndGet();
                } else if (resp.statusCode() == 409) {
                    conflictCount.incrementAndGet();
                }
                return resp.statusCode();
            }));
        }

        ready.await();
        go.countDown();

        for (Future<Integer> f : futures) {
            assertThat(f.get()).isIn(201, 409);
        }
        pool.shutdown();

        assertThat(createdCount.get()).isGreaterThanOrEqualTo(1);
        assertThat(createdCount.get() + conflictCount.get()).isEqualTo(threads);
    }

    @Test
    void concurrentIdempotentRetriesAndMixedTrafficMaintainLowP95Latency() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        int retryThreads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch ready = new CountDownLatch(retryThreads);
        CountDownLatch go = new CountDownLatch(1);

        String sharedKey = "load-idemp-" + UUID.randomUUID();
        String sharedBody = """
                {
                  "patient": { "name": "Idemp Load", "email": "idemp-load@example.pt" },
                  "specialtyCode": "GENERAL_PRACTICE",
                  "startsAt": "2028-06-01T11:00:00Z"
                }
                """;

        Set<String> observedIds = Collections.synchronizedSet(new HashSet<>());
        List<Long> latenciesMs = Collections.synchronizedList(new ArrayList<>());
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < retryThreads; i++) {
            futures.add(pool.submit(() -> {
                HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/appointments"))
                        .header("Content-Type", "application/json")
                        .header("Authorization", USER_AUTH)
                        .header("Idempotency-Key", sharedKey)
                        .POST(HttpRequest.BodyPublishers.ofString(sharedBody))
                        .build();
                ready.countDown();
                go.await();
                long t0 = System.nanoTime();
                HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                latenciesMs.add((System.nanoTime() - t0) / 1_000_000);
                assertThat(resp.statusCode()).isIn(201, 409);
                if (resp.statusCode() == 201) {
                    Matcher m = APPOINTMENT_ID_PATTERN.matcher(resp.body());
                    assertThat(m.find()).isTrue();
                    observedIds.add(m.group(1));
                }
                return null;
            }));
        }

        ready.await();
        go.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        assertThat(observedIds).hasSize(1);

        // Mixed read/write burst
        String[] specialties = {"CARDIOLOGY", "DERMATOLOGY", "GENERAL_PRACTICE", "PEDIATRICS"};
        OffsetDateTime base = OffsetDateTime.parse("2028-07-01T08:00:00Z");
        List<Future<?>> mixedFutures = new ArrayList<>();

        for (int i = 0; i < 30; i++) {
            final int idx = i;
            mixedFutures.add(pool.submit(() -> {
                String body = """
                        {
                          "patient": { "name": "Mixed %d", "email": "mixed%d@example.pt" },
                          "specialtyCode": "%s",
                          "startsAt": "%s"
                        }
                        """.formatted(idx, idx, specialties[idx % specialties.length], base.plusHours(idx));
                HttpRequest postReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/appointments"))
                        .header("Content-Type", "application/json")
                        .header("Authorization", USER_AUTH)
                        .header("Idempotency-Key", "mixed-" + idx + "-" + UUID.randomUUID())
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();
                long t0 = System.nanoTime();
                HttpResponse<String> postResp = client.send(postReq, HttpResponse.BodyHandlers.ofString());
                latenciesMs.add((System.nanoTime() - t0) / 1_000_000);
                assertThat(postResp.statusCode()).isIn(201, 409);

                HttpRequest getReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/appointments?page=0&size=20"))
                        .header("Authorization", ADMIN_AUTH)
                        .GET()
                        .build();
                long t1 = System.nanoTime();
                HttpResponse<String> getResp = client.send(getReq, HttpResponse.BodyHandlers.ofString());
                latenciesMs.add((System.nanoTime() - t1) / 1_000_000);
                assertThat(getResp.statusCode()).isEqualTo(200);
                return null;
            }));
        }

        for (Future<?> f : mixedFutures) {
            f.get();
        }
        pool.shutdown();

        List<Long> sorted = latenciesMs.stream().sorted().toList();
        long p95 = sorted.get((int) Math.ceil(sorted.size() * 0.95) - 1);
        System.out.printf("[LOAD] requests=%d p95_ms=%d%n", sorted.size(), p95);
        assertThat(p95).isLessThan(2000L);
    }
}
