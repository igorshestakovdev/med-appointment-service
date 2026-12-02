package com.uphill.appointments.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.uphill.appointments.config.AppConfig;
import com.uphill.appointments.exception.GlobalExceptionHandler;
import com.uphill.appointments.config.RequestIdFilter;
import com.uphill.appointments.config.SecurityConfig;
import com.uphill.appointments.config.props.SecurityProperties;
import com.uphill.appointments.dto.service.AppointmentResultDTO;
import com.uphill.appointments.dto.service.CreateAppointmentCommandDTO;
import com.uphill.appointments.dto.service.ListAppointmentsResultDTO;
import com.uphill.appointments.service.BookingService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = AppointmentControllerImpl.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class, RequestIdFilter.class, AppConfig.class})
@EnableConfigurationProperties(SecurityProperties.class)
@TestPropertySource(properties = {
        "app.security.user-username=patient-demo",
        "app.security.user-password=patient-pass",
        "app.security.admin-username=admin-demo",
        "app.security.admin-password=admin-pass"
})
class AppointmentControllerWebTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private BookingService bookingService;

    @Test
    void anonymousAccessReturns401() throws Exception {

        mockMvc.perform(get("/appointments"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void userCannotListAppointmentsReturns403() throws Exception {

        mockMvc.perform(get("/appointments")
                        .with(httpBasic("patient-demo", "patient-pass")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void adminCannotCreateAppointmentReturns403() throws Exception {

        mockMvc.perform(post("/appointments")
                        .with(httpBasic("admin-demo", "admin-pass"))
                        .header("Idempotency-Key", "key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "patient": { "name": "Maria", "email": "maria@example.pt" },
                                  "specialtyCode": "CARDIOLOGY",
                                  "startsAt": "2027-01-10T10:00:00Z"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void invalidRequestBodyReturns400() throws Exception {

        mockMvc.perform(post("/appointments")
                        .with(httpBasic("patient-demo", "patient-pass"))
                        .header("Idempotency-Key", "key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "patient": { "name": "", "email": "not-an-email" },
                                  "specialtyCode": "",
                                  "startsAt": "2027-01-10T10:00:00Z"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void userCreatesAppointmentBoundToAuthenticatedPrincipal() throws Exception {

        UUID appointmentId = UUID.randomUUID();
        CreateAppointmentCommandDTO expectedCommand = new CreateAppointmentCommandDTO(
                "patient-demo",
                "key-1",
                "Maria",
                "maria@example.pt",
                "CARDIOLOGY",
                OffsetDateTime.parse("2027-01-10T10:00:00Z")
        );
        when(bookingService.createAppointment(expectedCommand))
                .thenReturn(new AppointmentResultDTO(
                        appointmentId,
                        "patient-demo",
                        OffsetDateTime.parse("2027-01-10T10:00:00Z"),
                        OffsetDateTime.parse("2027-01-10T10:30:00Z"),
                        "CARDIOLOGY",
                        "Cardiology",
                        3L,
                        "Dr. Beatriz Ferreira",
                        3L,
                        "ROOM-201"
                ));

        mockMvc.perform(post("/appointments")
                        .with(httpBasic("patient-demo", "patient-pass"))
                        .header("Idempotency-Key", "key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "patient": { "name": "Maria", "email": "maria@example.pt" },
                                  "specialtyCode": "CARDIOLOGY",
                                  "startsAt": "2027-01-10T10:00:00Z"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().exists("X-Request-Id"))
                .andExpect(jsonPath("$.appointmentId").value(appointmentId.toString()));

        verify(bookingService).createAppointment(expectedCommand);
    }

    @Test
    void adminListsAppointmentsAndRejectsOversizedPage() throws Exception {

        when(bookingService.listAppointments(0, 1))
                .thenReturn(new ListAppointmentsResultDTO(List.of(), 0, 1, 0, 0));

        mockMvc.perform(get("/appointments?page=0&size=1")
                        .with(httpBasic("admin-demo", "admin-pass")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.size").value(1));

        UUID appointmentId = UUID.randomUUID();
        when(bookingService.listAppointments(0, 2))
                .thenReturn(new ListAppointmentsResultDTO(
                        List.of(new AppointmentResultDTO(
                                appointmentId,
                                "patient-demo",
                                OffsetDateTime.parse("2027-01-10T10:00:00Z"),
                                OffsetDateTime.parse("2027-01-10T10:30:00Z"),
                                "CARDIOLOGY",
                                "Cardiology",
                                3L,
                                "Dr. Beatriz Ferreira",
                                3L,
                                "ROOM-201"
                        )),
                        0, 2, 1, 1
                ));

        mockMvc.perform(get("/appointments?page=0&size=2")
                        .with(httpBasic("admin-demo", "admin-pass")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].appointmentId").value(appointmentId.toString()))
                .andExpect(jsonPath("$.items[0].patientReference").value("patient-demo"))
                .andExpect(jsonPath("$.items[0].specialtyCode").value("CARDIOLOGY"))
                .andExpect(jsonPath("$.items[0].doctorName").value("Dr. Beatriz Ferreira"))
                .andExpect(jsonPath("$.items[0].roomCode").value("ROOM-201"))
                .andExpect(jsonPath("$.page.totalElements").value(1));

        mockMvc.perform(get("/appointments?page=0&size=101")
                        .with(httpBasic("admin-demo", "admin-pass")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void returnsProper4xxStatusesForUnknownPathUnsupportedMethodAndMediaType() throws Exception {

        mockMvc.perform(get("/unknown-endpoint")
                        .with(httpBasic("patient-demo", "patient-pass")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        mockMvc.perform(delete("/appointments")
                        .with(httpBasic("patient-demo", "patient-pass")))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));

        mockMvc.perform(post("/appointments")
                        .with(httpBasic("patient-demo", "patient-pass"))
                        .header("Idempotency-Key", "key-1")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("plain text"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    void replacesUnsafeRequestIdHeaderWithGeneratedUuid() throws Exception {

        when(bookingService.listAppointments(0, 1))
                .thenReturn(new ListAppointmentsResultDTO(List.of(), 0, 1, 0, 0));

        mockMvc.perform(get("/appointments?page=0&size=1")
                        .with(httpBasic("admin-demo", "admin-pass"))
                        .header("X-Request-Id", "bad\nvalue with spaces"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id",
                        org.hamcrest.Matchers.matchesPattern("^[0-9a-fA-F-]{36}$")));
    }
}
