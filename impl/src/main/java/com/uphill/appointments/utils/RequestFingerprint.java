package com.uphill.appointments.utils;

import com.uphill.appointments.dto.service.CreateAppointmentCommandDTO;
import lombok.experimental.UtilityClass;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

@UtilityClass
public final class RequestFingerprint {

    private static final String VERSION_PREFIX = "v2:";

    public static String compute(CreateAppointmentCommandDTO command) {

        String canonical = VERSION_PREFIX
                + lengthPrefixed(command.getSpecialtyCode().trim().toUpperCase(Locale.ROOT))
                + lengthPrefixed(command.getStartsAt().toInstant().toString())
                + lengthPrefixed(command.getPatientName().trim())
                + lengthPrefixed(command.getPatientEmail().trim().toLowerCase(Locale.ROOT));

        try {

            byte[] digest =
                    MessageDigest
                            .getInstance("SHA-256")
                            .digest(canonical.getBytes(StandardCharsets.UTF_8));

            return HexFormat.of().formatHex(digest);

        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private static String lengthPrefixed(String value) {
        return value.length() + ":" + value + "|";
    }
}
