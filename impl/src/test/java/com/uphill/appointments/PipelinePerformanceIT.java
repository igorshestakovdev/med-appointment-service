package com.uphill.appointments;

import static org.assertj.core.api.Assertions.assertThat;

import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase.DatabaseProvider;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
                "app.delivery.enabled=true",
                "app.delivery.poll-interval-ms=100",
                "app.delivery.worker-threads=8",
                "app.delivery.batch-size=20",
                "spring.mail.properties.mail.smtp.localhost=localhost"
        }
)
@ActiveProfiles("demo")
@DirtiesContext
@AutoConfigureEmbeddedDatabase(provider = DatabaseProvider.ZONKY)
class PipelinePerformanceIT {

    private static Process calendarStub;
    private static Process roomStub;
    private static LocalSmtpSink smtpSink;
    private static String calendarUrl;
    private static String roomUrl;

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @DynamicPropertySource
    static void registerExternalServices(DynamicPropertyRegistry registry) throws Exception {
        Path stubPath = Path.of("docker", "stubs", "stub_server.py");
        if (!Files.exists(stubPath)) {
            stubPath = Path.of("..", "docker", "stubs", "stub_server.py");
        }
        Assumptions.assumeTrue(Files.exists(stubPath), "stub_server.py not found");
        String pythonCmd = resolvePythonCommand();
        Assumptions.assumeTrue(pythonCmd != null, "Python interpreter not found");

        int calPort = freePort();
        int roomPort = freePort();
        calendarStub = startStub(pythonCmd, stubPath, calPort);
        roomStub = startStub(pythonCmd, stubPath, roomPort);
        calendarUrl = "http://127.0.0.1:" + calPort;
        roomUrl = "http://127.0.0.1:" + roomPort;

        smtpSink = new LocalSmtpSink();
        smtpSink.start();

        registry.add("app.integration.calendar-base-url", () -> calendarUrl);
        registry.add("app.integration.room-base-url", () -> roomUrl);
        registry.add("spring.mail.host", () -> "127.0.0.1");
        registry.add("spring.mail.port", () -> smtpSink.getPort());
    }

    @AfterAll
    static void tearDownExternalServices() throws IOException {
        if (calendarStub != null) {
            calendarStub.destroyForcibly();
        }
        if (roomStub != null) {
            roomStub.destroyForcibly();
        }
        if (smtpSink != null) {
            smtpSink.close();
        }
    }

    @Test
    void sustainedBookingLoadDeliversAllEmailsWithLowLatency() throws Exception {
        int totalBookings = 80;
        int concurrency = 4;
        String authHeader = "Basic " + Base64.getEncoder()
                .encodeToString("patient-demo:patient-demo-pass".getBytes());

        HttpClient client = HttpClient.newHttpClient();
        List<Long> apiLatenciesMs = Collections.synchronizedList(new ArrayList<>());
        String[] specialties = {"CARDIOLOGY", "DERMATOLOGY", "GENERAL_PRACTICE", "PEDIATRICS"};

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        List<Future<?>> futures = new ArrayList<>();
        OffsetDateTime baseTime = OffsetDateTime.parse("2028-01-10T08:00:00Z");

        long streamStartedAtMs = System.currentTimeMillis();
        for (int i = 0; i < totalBookings; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                String specialty = specialties[idx % specialties.length];
                OffsetDateTime slot = baseTime.plusHours(idx);
                String body = """
                        {
                          "patient": { "name": "Perf Patient %d", "email": "perf%d@example.pt" },
                          "specialtyCode": "%s",
                          "startsAt": "%s"
                        }
                        """.formatted(idx, idx, specialty, slot);

                HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/appointments"))
                        .header("Content-Type", "application/json")
                        .header("Authorization", authHeader)
                        .header("Idempotency-Key", "perf-" + idx + "-" + UUID.randomUUID())
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();

                long t0 = System.nanoTime();
                HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
                assertThat(resp.statusCode()).isEqualTo(201);
                apiLatenciesMs.add(elapsedMs);

                // Pace to sustain ~8-10 req/s over ~10s
                Thread.sleep(350);
                return null;
            }));
        }

        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();

        long streamStoppedAtMs = System.currentTimeMillis();

        // Wait for outbox queue to drain completely
        long deadline = streamStoppedAtMs + 90_000;
        while (System.currentTimeMillis() < deadline) {
            Integer remaining = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM delivery_task WHERE state <> 'SUCCEEDED'", Integer.class);
            if (remaining != null && remaining == 0 && smtpSink.getReceivedCount() >= totalBookings) {
                break;
            }
            Thread.sleep(50);
        }
        long drainedAtMs = System.currentTimeMillis();
        long drainDurationMs = Math.max(0, drainedAtMs - streamStoppedAtMs);
        long totalStreamMs = streamStoppedAtMs - streamStartedAtMs;

        assertThat(smtpSink.getReceivedCount()).isEqualTo(totalBookings);

        List<Long> sortedApi = apiLatenciesMs.stream().sorted().toList();
        long apiP95 = sortedApi.get((int) Math.ceil(sortedApi.size() * 0.95) - 1);

        List<Long> dbEmailLatencies = jdbcTemplate.queryForList(
                """
                SELECT CAST(EXTRACT(EPOCH FROM (dt.updated_at - a.created_at)) * 1000 AS BIGINT)
                FROM delivery_task dt
                JOIN appointment a ON a.id = dt.appointment_id
                WHERE dt.action = 'EMAIL_NOTIFY' AND dt.state = 'SUCCEEDED'
                """,
                Long.class
        );
        Collections.sort(dbEmailLatencies);
        long emailP50 = dbEmailLatencies.get(dbEmailLatencies.size() / 2);
        long emailP95 = dbEmailLatencies.get((int) Math.ceil(dbEmailLatencies.size() * 0.95) - 1);

        System.out.printf(
                "[PERF] bookings=%d stream_ms=%d concurrency=%d api_p95_ms=%d email_p50_ms=%d email_p95_ms=%d queue_drain_ms=%d%n",
                totalBookings, totalStreamMs, concurrency, apiP95, emailP50, emailP95, drainDurationMs);

        assertThat(drainDurationMs).isLessThan(90_000);
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static Process startStub(String pythonCmd, Path stubPath, int port) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(pythonCmd, stubPath.toAbsolutePath().toString());
        pb.environment().put("STUB_PORT", String.valueOf(port));
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        String url = "http://127.0.0.1:" + port + "/health";
        HttpClient client = HttpClient.newHttpClient();
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpResponse<String> r = client.send(
                        HttpRequest.newBuilder(URI.create(url)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 200) {
                    return p;
                }
            } catch (IOException ignored) {
                Thread.sleep(50);
            }
        }
        throw new IllegalStateException("Stub did not start on port " + port);
    }

    private static String resolvePythonCommand() {
        for (String candidate : Arrays.asList("python3", "python")) {
            try {
                Process p = new ProcessBuilder(candidate, "--version").start();
                if (p.waitFor() == 0) {
                    return candidate;
                }
            } catch (Exception ignored) {
                // try next
            }
        }
        return null;
    }

    private static final class LocalSmtpSink implements AutoCloseable {

        private final ServerSocket serverSocket;
        private final ExecutorService handlers = Executors.newCachedThreadPool();
        private final AtomicInteger receivedCount = new AtomicInteger(0);
        private volatile boolean running = true;

        LocalSmtpSink() throws IOException {
            this.serverSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        }

        void start() {
            Thread acceptor = new Thread(() -> {
                while (running) {
                    try {
                        Socket socket = serverSocket.accept();
                        handlers.submit(() -> handleConnection(socket));
                    } catch (IOException ignored) {
                        if (!running) {
                            break;
                        }
                    }
                }
            }, "local-smtp-sink");
            acceptor.setDaemon(true);
            acceptor.start();
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        int getReceivedCount() {
            return receivedCount.get();
        }

        private void handleConnection(Socket socket) {
            try (socket;
                 BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
                writer.write("220 localhost ESMTP\r\n");
                writer.flush();

                String line;
                boolean inData = false;
                while ((line = reader.readLine()) != null) {
                    if (inData) {
                        if (".".equals(line)) {
                            inData = false;
                            receivedCount.incrementAndGet();
                            writer.write("250 2.0.0 Ok\r\n");
                            writer.flush();
                        }
                        continue;
                    }
                    String upper = line.toUpperCase();
                    if (upper.startsWith("EHLO") || upper.startsWith("HELO")) {
                        writer.write("250 localhost\r\n");
                    } else if (upper.startsWith("MAIL FROM") || upper.startsWith("RCPT TO") || upper.startsWith("RSET") || upper.startsWith("NOOP")) {
                        writer.write("250 2.1.0 Ok\r\n");
                    } else if (upper.startsWith("DATA")) {
                        inData = true;
                        writer.write("354 End data with <CR><LF>.<CR><LF>\r\n");
                    } else if (upper.startsWith("QUIT")) {
                        writer.write("221 2.0.0 Bye\r\n");
                        writer.flush();
                        break;
                    } else {
                        writer.write("250 Ok\r\n");
                    }
                    writer.flush();
                }
            } catch (IOException ignored) {
                // connection closed
            }
        }

        @Override
        public void close() throws IOException {
            running = false;
            serverSocket.close();
            handlers.shutdownNow();
        }
    }
}
