package com.uphill.appointments.utils;

import static org.assertj.core.api.Assertions.assertThat;

import com.uphill.appointments.dto.service.CreateAppointmentCommandDTO;
import java.time.OffsetDateTime;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class RequestFingerprintTest {

    @Test
    void preventsPipeDelimiterCollisionsAcrossFields() {

        CreateAppointmentCommandDTO first = new CreateAppointmentCommandDTO(
                "user1",
                "key-1",
                "2027-01-01T10:00:00Z|Alice",
                "alice@example.com",
                "CARDIOLOGY",
                OffsetDateTime.parse("2027-01-01T10:00:00Z")
        );
        CreateAppointmentCommandDTO second = new CreateAppointmentCommandDTO(
                "user1",
                "key-1",
                "Alice",
                "alice@example.com",
                "CARDIOLOGY|2027-01-01T10:00:00Z",
                OffsetDateTime.parse("2027-01-01T10:00:00Z")
        );

        assertThat(RequestFingerprint.compute(first))
                .isNotEqualTo(RequestFingerprint.compute(second))
                .hasSize(64);
    }

    @Test
    void normalizesCaseUsingRootLocale() {

        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            CreateAppointmentCommandDTO upper = new CreateAppointmentCommandDTO(
                    "user1",
                    "key-1",
                    "Alice",
                    "INFO@EXAMPLE.COM",
                    "CARDIOLOGY",
                    OffsetDateTime.parse("2027-01-01T10:00:00Z")
            );
            CreateAppointmentCommandDTO lower = new CreateAppointmentCommandDTO(
                    "user1",
                    "key-1",
                    "Alice",
                    "info@example.com",
                    "cardiology",
                    OffsetDateTime.parse("2027-01-01T10:00:00Z")
            );

            assertThat(RequestFingerprint.compute(upper))
                    .isEqualTo(RequestFingerprint.compute(lower));
        } finally {
            Locale.setDefault(previous);
        }
    }
}
