package com.uphill.appointments.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.uphill.appointments.config.props.IntegrationProperties;
import com.uphill.appointments.dto.model.AppointmentDetailsDTO;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

class StubServerClientIT {

    private static Process stubProcess;
    private static String baseUrl;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @BeforeAll
    static void startStubServer() throws Exception {
        Path stubPath = Path.of("docker", "stubs", "stub_server.py");
        if (!Files.exists(stubPath)) {
            stubPath = Path.of("..", "docker", "stubs", "stub_server.py");
        }
        Assumptions.assumeTrue(Files.exists(stubPath), "stub_server.py not found");

        String pythonCmd = resolvePythonCommand();
        Assumptions.assumeTrue(pythonCmd != null, "Python interpreter not found");

        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        ProcessBuilder pb = new ProcessBuilder(pythonCmd, stubPath.toAbsolutePath().toString());
        pb.environment().put("STUB_PORT", String.valueOf(port));
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        stubProcess = pb.start();
        baseUrl = "http://127.0.0.1:" + port;

        HttpClient client = HttpClient.newHttpClient();
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpResponse<String> resp = client.send(
                        HttpRequest.newBuilder(URI.create(baseUrl + "/health")).GET().build(),
                        HttpResponse.BodyHandlers.ofString()
                );
                if (resp.statusCode() == 200) {
                    return;
                }
            } catch (IOException ignored) {
                Thread.sleep(50);
            }
        }
        throw new IllegalStateException("Stub server did not start on port " + port);
    }

    @AfterAll
    static void stopStubServer() {
        if (stubProcess != null) {
            stubProcess.destroyForcibly();
        }
    }

    @Test
    void calendarAndRoomClientsPersistAndReturnAppointmentDetailsViaStub() throws Exception {
        IntegrationProperties properties = new IntegrationProperties(
                baseUrl,
                baseUrl,
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                "appointments@uphill.pt",
                "Europe/Lisbon"
        );
        RestClient.Builder builder = RestClient.builder()
                .messageConverters(converters -> {
                    converters.removeIf(MappingJackson2HttpMessageConverter.class::isInstance);
                    converters.add(new MappingJackson2HttpMessageConverter(OBJECT_MAPPER));
                });
        CalendarClientImpl calendarClient = new CalendarClientImpl(builder.clone(), properties);
        RoomReservationClientImpl roomClient = new RoomReservationClientImpl(builder.clone(), properties);

        UUID appointmentId = UUID.randomUUID();
        OffsetDateTime startsAt = OffsetDateTime.parse("2027-06-15T10:00:00Z");
        OffsetDateTime endsAt = OffsetDateTime.parse("2027-06-15T10:30:00Z");
        AppointmentDetailsDTO details = new AppointmentDetailsDTO(
                appointmentId,
                "patient-stub",
                "Maria Silva",
                "maria@example.pt",
                startsAt,
                endsAt,
                "CARDIOLOGY",
                "Cardiology",
                3L,
                "Dr. Beatriz Ferreira",
                5L,
                "ROOM-201"
        );

        calendarClient.updateDoctorCalendar(details);
        roomClient.reserveRoom(details);

        RestClient reader = RestClient.builder().baseUrl(baseUrl).build();

        String calendarBody = reader.get()
                .uri("/calendar/appointments/{id}", appointmentId)
                .retrieve()
                .body(String.class);
        JsonNode calendarJson = OBJECT_MAPPER.readTree(calendarBody);
        assertThat(calendarJson.get("appointmentId").asText()).isEqualTo(appointmentId.toString());
        assertThat(calendarJson.get("doctorId").asLong()).isEqualTo(3L);
        assertThat(OffsetDateTime.parse(calendarJson.get("startsAt").asText())).isEqualTo(startsAt);

        String roomBody = reader.get()
                .uri("/reservations/{id}", appointmentId)
                .retrieve()
                .body(String.class);
        JsonNode roomJson = OBJECT_MAPPER.readTree(roomBody);
        assertThat(roomJson.get("appointmentId").asText()).isEqualTo(appointmentId.toString());
        assertThat(roomJson.get("roomId").asLong()).isEqualTo(5L);
        assertThat(OffsetDateTime.parse(roomJson.get("startsAt").asText())).isEqualTo(startsAt);
    }

    @Test
    void stubRejectsEmptyOrMalformedPutRequests() {
        RestClient client = RestClient.builder().baseUrl(baseUrl).build();

        assertThatThrownBy(() -> client.put()
                .uri("/calendar/appointments/{id}", UUID.randomUUID())
                .body("{}")
                .retrieve()
                .toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.class)
                .satisfies(ex -> assertThat(((HttpClientErrorException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
    }

    private static String resolvePythonCommand() {
        for (String candidate : new String[]{"python3", "python"}) {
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
}
