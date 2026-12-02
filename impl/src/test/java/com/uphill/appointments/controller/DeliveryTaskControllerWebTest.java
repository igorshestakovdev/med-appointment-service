package com.uphill.appointments.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.uphill.appointments.config.AppConfig;
import com.uphill.appointments.config.RequestIdFilter;
import com.uphill.appointments.config.SecurityConfig;
import com.uphill.appointments.config.props.SecurityProperties;
import com.uphill.appointments.dto.model.DeliveryAction;
import com.uphill.appointments.dto.model.DeliveryState;
import com.uphill.appointments.dto.model.DeliveryTaskViewDTO;
import com.uphill.appointments.exception.DeliveryTaskNotFoundException;
import com.uphill.appointments.exception.DeliveryTaskNotRetryableException;
import com.uphill.appointments.exception.GlobalExceptionHandler;
import com.uphill.appointments.service.DeliveryService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = DeliveryTaskControllerImpl.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class, RequestIdFilter.class, AppConfig.class})
@EnableConfigurationProperties(SecurityProperties.class)
@TestPropertySource(properties = {
        "app.security.user-username=patient-demo",
        "app.security.user-password=patient-pass",
        "app.security.admin-username=admin-demo",
        "app.security.admin-password=admin-pass"
})
class DeliveryTaskControllerWebTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DeliveryService deliveryService;

    @Test
    void anonymousAccessReturns401() throws Exception {

        mockMvc.perform(get("/delivery-tasks"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void userRoleCannotAccessDeliveryTasksReturns403() throws Exception {

        mockMvc.perform(get("/delivery-tasks")
                        .with(httpBasic("patient-demo", "patient-pass")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void adminListsTasksWithoutFiltersAndWithBlankState() throws Exception {

        UUID appointmentId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.parse("2027-01-10T10:00:00Z");
        DeliveryTaskViewDTO view = new DeliveryTaskViewDTO(
                10L,
                appointmentId,
                DeliveryAction.EMAIL_NOTIFY,
                DeliveryState.PENDING,
                0,
                now,
                null,
                "Waiting for prerequisite(s): CALENDAR_UPDATE (PENDING)",
                now,
                now
        );

        when(deliveryService.listTasks(null, null, 100)).thenReturn(List.of(view));

        mockMvc.perform(get("/delivery-tasks")
                        .with(httpBasic("admin-demo", "admin-pass")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(10))
                .andExpect(jsonPath("$.items[0].appointmentId").value(appointmentId.toString()))
                .andExpect(jsonPath("$.items[0].action").value("EMAIL_NOTIFY"))
                .andExpect(jsonPath("$.items[0].state").value("PENDING"))
                .andExpect(jsonPath("$.items[0].blockingReason")
                        .value("Waiting for prerequisite(s): CALENDAR_UPDATE (PENDING)"));

        mockMvc.perform(get("/delivery-tasks?state=   ")
                        .with(httpBasic("admin-demo", "admin-pass")))
                .andExpect(status().isOk());

        verify(deliveryService, org.mockito.Mockito.times(2)).listTasks(null, null, 100);
    }

    @Test
    void adminListsTasksWithAppointmentIdAndTrimmedState() throws Exception {

        UUID appointmentId = UUID.randomUUID();
        when(deliveryService.listTasks(appointmentId, DeliveryState.FAILED, 10)).thenReturn(List.of());

        mockMvc.perform(get("/delivery-tasks")
                        .param("appointmentId", appointmentId.toString())
                        .param("state", " failed ")
                        .param("limit", "10")
                        .with(httpBasic("admin-demo", "admin-pass")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());

        verify(deliveryService).listTasks(appointmentId, DeliveryState.FAILED, 10);
    }

    @Test
    void invalidStateReturns400() throws Exception {

        mockMvc.perform(get("/delivery-tasks?state=BOGUS")
                        .with(httpBasic("admin-demo", "admin-pass")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void adminRetriesFailedTask() throws Exception {

        UUID appointmentId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.parse("2027-01-10T10:00:00Z");
        DeliveryTaskViewDTO retried = new DeliveryTaskViewDTO(
                42L,
                appointmentId,
                DeliveryAction.CALENDAR_UPDATE,
                DeliveryState.PENDING,
                0,
                now,
                null,
                null,
                now,
                now
        );
        when(deliveryService.retryFailedTask(42L)).thenReturn(retried);

        mockMvc.perform(post("/delivery-tasks/42/retry")
                        .with(httpBasic("admin-demo", "admin-pass")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.state").value("PENDING"));
    }

    @Test
    void retryReturns404WhenTaskMissingAnd409WhenNotRetryable() throws Exception {

        when(deliveryService.retryFailedTask(999L)).thenThrow(new DeliveryTaskNotFoundException(999L));
        when(deliveryService.retryFailedTask(100L))
                .thenThrow(new DeliveryTaskNotRetryableException(100L, DeliveryState.SUCCEEDED));

        mockMvc.perform(post("/delivery-tasks/999/retry")
                        .with(httpBasic("admin-demo", "admin-pass")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DELIVERY_TASK_NOT_FOUND"));

        mockMvc.perform(post("/delivery-tasks/100/retry")
                        .with(httpBasic("admin-demo", "admin-pass")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DELIVERY_TASK_NOT_RETRYABLE"));
    }
}
