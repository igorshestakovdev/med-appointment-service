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
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Full-stack HTTP integration tests covering appointments, delivery-tasks, security, and actuator endpoints.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
                "app.delivery.enabled=false"
        }
)
@ActiveProfiles("demo")
@AutoConfigureEmbeddedDatabase(provider = DatabaseProvider.ZONKY)
class HttpApiEndToEndIT {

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
    void fullHttpFlowCreateListDeliveryTasksAndActuator() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + port;
        String key = "http-e2e-" + UUID.randomUUID();
        String payload = """
                {
                  "patient": { "name": "HTTP E2E", "email": "httpe2e@example.pt" },
                  "specialtyCode": "CARDIOLOGY",
                  "startsAt": "2028-09-01T10:00:00Z"
                }
                """;

        // 1. Create appointment
        HttpResponse<String> created = client.send(
                HttpRequest.newBuilder(URI.create(base + "/appointments"))
                        .header("Content-Type", "application/json")
                        .header("Authorization", USER_AUTH)
                        .header("Idempotency-Key", key)
                        .POST(HttpRequest.BodyPublishers.ofString(payload))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.headers().firstValue("X-Request-Id")).isPresent();

        // 2. Idempotent replay
        HttpResponse<String> replayed = client.send(
                HttpRequest.newBuilder(URI.create(base + "/appointments"))
                        .header("Content-Type", "application/json")
                        .header("Authorization", USER_AUTH)
                        .header("Idempotency-Key", key)
                        .POST(HttpRequest.BodyPublishers.ofString(payload))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(replayed.statusCode()).isEqualTo(201);
        int idIdx = created.body().indexOf("\"appointmentId\":\"") + 17;
        String appointmentId = created.body().substring(idIdx, idIdx + 36);
        assertThat(replayed.body()).contains("\"appointmentId\":\"" + appointmentId + "\"");

        // 3. Admin lists appointments & delivery tasks
        HttpResponse<String> listResp = client.send(
                HttpRequest.newBuilder(URI.create(base + "/appointments?page=0&size=10"))
                        .header("Authorization", ADMIN_AUTH)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(listResp.statusCode()).isEqualTo(200);
        assertThat(listResp.body()).contains("CARDIOLOGY");

        HttpResponse<String> tasksResp = client.send(
                HttpRequest.newBuilder(URI.create(base + "/delivery-tasks?limit=10"))
                        .header("Authorization", ADMIN_AUTH)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(tasksResp.statusCode()).isEqualTo(200);

        // 4. Retry non-existent task -> 404
        HttpResponse<String> retryMissing = client.send(
                HttpRequest.newBuilder(URI.create(base + "/delivery-tasks/999999/retry"))
                        .header("Authorization", ADMIN_AUTH)
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(retryMissing.statusCode()).isEqualTo(404);

        // 5. Actuator health
        HttpResponse<String> health = client.send(
                HttpRequest.newBuilder(URI.create(base + "/actuator/health"))
                        .header("Authorization", ADMIN_AUTH)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(health.statusCode()).isEqualTo(200);
    }
}
