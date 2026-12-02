package com.uphill.appointments.dto.model;

import java.util.UUID;
import lombok.Value;

public sealed interface BookingClaimResultDTO {

    @Value
    class Claimed implements BookingClaimResultDTO {

        private long requestId;
    }

    @Value
    class Replay implements BookingClaimResultDTO {

        private UUID appointmentId;
    }

    final class FingerprintMismatch implements BookingClaimResultDTO {
    }

    final class InProgress implements BookingClaimResultDTO {
    }
}
