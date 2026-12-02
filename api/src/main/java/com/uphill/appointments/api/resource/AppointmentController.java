package com.uphill.appointments.api.resource;

import com.uphill.appointments.api.dto.appointment.create.CreateAppointmentRequest;
import com.uphill.appointments.api.dto.appointment.create.CreateAppointmentResponse;
import com.uphill.appointments.api.dto.appointment.list.ListAppointmentsResponse;
import com.uphill.appointments.api.dto.error.ApiErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;

@Validated
@RequestMapping("/appointments")
@Tag(
        name = "Appointments",
        description = "Book medical appointments and review scheduled bookings."
)
public interface AppointmentController {

    @Operation(
            summary = "Book an appointment",
            description = "Creates a new medical appointment for the authenticated patient using the requested "
                    + "specialty and start time. Automatically assigns an available doctor and room, calculates the "
                    + "end time from the specialty duration, and queues outbox delivery tasks. Requires an "
                    + "Idempotency-Key header so safe retries with the same payload replay the original booking. "
                    + "Requires the USER role."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Appointment booked (or replayed for a matching idempotency key)"),
            @ApiResponse(responseCode = "400", description = "Invalid request payload or missing/invalid Idempotency-Key header",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Authentication credentials are missing or invalid",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Insufficient permissions (requires USER role)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Requested medical specialty was not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "No available doctor or room capacity for the requested slot, "
                    + "or Idempotency-Key was reused with a different payload",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "High booking contention; please retry the request",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CreateAppointmentResponse createAppointment(
            @Parameter(
                    description = "Unique client-generated key to make booking requests idempotent across retries (max 128 characters).",
                    required = true,
                    example = "req-123e4567-e89b-12d3-a456-426614174000"
            )
            @RequestHeader("Idempotency-Key")
            @NotBlank(message = "Idempotency-Key header must not be blank")
            @Size(max = 128, message = "Idempotency-Key must not exceed 128 characters")
            String idempotencyKey,
            @Valid @RequestBody CreateAppointmentRequest request
    );

    @Operation(
            summary = "List appointments",
            description = "Returns a paginated list of scheduled appointments. Intended for administrative overview. "
                    + "Requires the ADMIN role."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Paginated list of appointments returned"),
            @ApiResponse(responseCode = "400", description = "Invalid pagination parameters",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Authentication credentials are missing or invalid",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Insufficient permissions (requires ADMIN role)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    @GetMapping
    ListAppointmentsResponse listAppointments(
            @Parameter(description = "Zero-based page index.", example = "0")
            @RequestParam(name = "page", defaultValue = "0")
            @Min(value = 0, message = "Page index must be 0 or greater")
            int page,
            @Parameter(description = "Number of appointments per page (1 to 100).", example = "20")
            @RequestParam(name = "size", defaultValue = "20")
            @Min(value = 1, message = "Page size must be at least 1")
            @Max(value = 100, message = "Page size must not exceed 100")
            int size
    );
}
