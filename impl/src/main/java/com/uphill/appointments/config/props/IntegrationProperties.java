package com.uphill.appointments.config.props;

import java.time.Duration;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@NoArgsConstructor
@ConfigurationProperties(prefix = "app.integration")
public class IntegrationProperties {

    @Setter
    private String calendarBaseUrl;
    @Setter
    private String roomBaseUrl;
    private Duration connectTimeout = Duration.ofSeconds(2);
    private Duration readTimeout = Duration.ofSeconds(5);
    private String emailFrom = "appointments@uphill.pt";
    private String clinicZoneId = "Europe/Lisbon";

    public IntegrationProperties(
            String calendarBaseUrl,
            String roomBaseUrl,
            Duration connectTimeout,
            Duration readTimeout,
            String emailFrom,
            String clinicZoneId
    ) {

        this.calendarBaseUrl = calendarBaseUrl;
        this.roomBaseUrl = roomBaseUrl;
        setConnectTimeout(connectTimeout);
        setReadTimeout(readTimeout);
        setEmailFrom(emailFrom);
        setClinicZoneId(clinicZoneId);
    }

    public void setConnectTimeout(Duration connectTimeout) {

        if (connectTimeout != null) {
            this.connectTimeout = connectTimeout;
        }
    }

    public void setReadTimeout(Duration readTimeout) {

        if (readTimeout != null) {
            this.readTimeout = readTimeout;
        }
    }

    public void setEmailFrom(String emailFrom) {

        if (emailFrom != null && !emailFrom.isBlank()) {
            this.emailFrom = emailFrom;
        }
    }

    public void setClinicZoneId(String clinicZoneId) {

        if (clinicZoneId != null && !clinicZoneId.isBlank()) {
            this.clinicZoneId = clinicZoneId;
        }
    }
}
