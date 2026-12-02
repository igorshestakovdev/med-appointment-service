package com.uphill.appointments.config.props;

import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@NoArgsConstructor
@ConfigurationProperties(prefix = "app.booking")
public class BookingProperties {

    private int maxContentionRetries = 5;
    private long retryBackoffMs = 15;
    private long maxHorizonDays = 730;

    public BookingProperties(int maxContentionRetries, long retryBackoffMs) {

        setMaxContentionRetries(maxContentionRetries);
        setRetryBackoffMs(retryBackoffMs);
    }

    public void setMaxContentionRetries(int maxContentionRetries) {

        if (maxContentionRetries > 0) {
            this.maxContentionRetries = maxContentionRetries;
        }
    }

    public void setRetryBackoffMs(long retryBackoffMs) {

        if (retryBackoffMs >= 0) {
            this.retryBackoffMs = retryBackoffMs;
        }
    }

    public void setMaxHorizonDays(long maxHorizonDays) {

        if (maxHorizonDays > 0) {
            this.maxHorizonDays = maxHorizonDays;
        }
    }
}
