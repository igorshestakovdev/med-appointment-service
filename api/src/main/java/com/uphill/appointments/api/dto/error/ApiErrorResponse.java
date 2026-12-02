package com.uphill.appointments.api.dto.error;

import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ApiErrorResponse {

    private String code;
    private String detail;
    private String requestId;
    private OffsetDateTime timestamp;
}
