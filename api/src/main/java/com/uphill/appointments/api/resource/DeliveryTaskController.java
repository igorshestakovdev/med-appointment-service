package com.uphill.appointments.api.resource;

import com.uphill.appointments.api.dto.delivery.DeliveryTaskData;
import com.uphill.appointments.api.dto.delivery.ListDeliveryTasksResponse;
import com.uphill.appointments.api.dto.error.ApiErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Validated
@RequestMapping("/delivery-tasks")
@Tag(
        name = "Delivery Tasks",
        description = "Inspect and retry asynchronous outbox delivery tasks (calendar updates, room reservations, and email notifications)."
)
public interface DeliveryTaskController {

    @Operation(
            summary = "List delivery tasks",
            description = "Lists outbox delivery tasks with optional filtering by appointment ID and task state. "
                    + "Useful for monitoring asynchronous post-booking integrations. Requires the ADMIN role."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "List of matching delivery tasks returned"),
            @ApiResponse(responseCode = "400", description = "Invalid state filter or limit value",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Authentication credentials are missing or invalid",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Insufficient permissions (requires ADMIN role)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    @GetMapping
    ListDeliveryTasksResponse listTasks(
            @Parameter(description = "Filter tasks belonging to a specific appointment UUID.")
            @RequestParam(name = "appointmentId", required = false) UUID appointmentId,
            @Parameter(description = "Filter by task state: PENDING, IN_PROGRESS, SUCCEEDED, or FAILED.", example = "FAILED")
            @RequestParam(name = "state", required = false) String state,
            @Parameter(description = "Maximum number of tasks to return (1 to 500).", example = "100")
            @RequestParam(name = "limit", defaultValue = "100") @Min(1) @Max(500) int limit
    );

    @Operation(
            summary = "Retry a failed delivery task",
            description = "Resets a delivery task in the FAILED state back to PENDING so the outbox worker can "
                    + "process it again immediately. Requires the ADMIN role."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Delivery task queued for retry"),
            @ApiResponse(responseCode = "400", description = "Invalid task ID",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Authentication credentials are missing or invalid",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Insufficient permissions (requires ADMIN role)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Delivery task with the given ID was not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Delivery task is not in the FAILED state and cannot be retried",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    @PostMapping("/{taskId}/retry")
    DeliveryTaskData retryTask(
            @Parameter(description = "Numeric ID of the failed delivery task to retry.", required = true, example = "42")
            @PathVariable("taskId") @Min(1) long taskId
    );
}
