package com.uphill.appointments.config.props;

import java.time.Duration;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@NoArgsConstructor
@ConfigurationProperties(prefix = "app.delivery")
public class DeliveryProperties {

    @Setter
    private boolean enabled = true;
    private long pollIntervalMs = 500;
    private int batchSize = 20;
    private int workerThreads = 4;
    private Duration leaseDuration = Duration.ofSeconds(30);
    private int maxAttempts = 5;
    private Duration initialBackoff = Duration.ofSeconds(2);
    private Duration maxBackoff = Duration.ofSeconds(60);
    @Setter
    private boolean retentionEnabled = true;
    private int taskRetentionDays = 30;
    private int bookingRequestRetentionDays = 30;
    private int retentionBatchSize = 1000;

    public DeliveryProperties(
            boolean enabled,
            long pollIntervalMs,
            int batchSize,
            Duration leaseDuration,
            int maxAttempts,
            Duration initialBackoff,
            Duration maxBackoff
    ) {

        this.enabled = enabled;
        setPollIntervalMs(pollIntervalMs);
        setBatchSize(batchSize);
        setLeaseDuration(leaseDuration);
        setMaxAttempts(maxAttempts);
        setInitialBackoff(initialBackoff);
        setMaxBackoff(maxBackoff);
    }

    public DeliveryProperties(
            boolean enabled,
            long pollIntervalMs,
            int batchSize,
            Duration leaseDuration,
            int maxAttempts,
            Duration initialBackoff,
            Duration maxBackoff,
            int workerThreads,
            boolean retentionEnabled,
            String retentionCron,
            int taskRetentionDays,
            int bookingRequestRetentionDays,
            int retentionBatchSize
    ) {

        this(enabled, pollIntervalMs, batchSize, leaseDuration, maxAttempts, initialBackoff, maxBackoff);
        setWorkerThreads(workerThreads);
        this.retentionEnabled = retentionEnabled;
        this.taskRetentionDays = taskRetentionDays;
        this.bookingRequestRetentionDays = bookingRequestRetentionDays;
        this.retentionBatchSize = retentionBatchSize;
    }

    public void setPollIntervalMs(long pollIntervalMs) {

        if (pollIntervalMs > 0) {
            this.pollIntervalMs = pollIntervalMs;
        }
    }

    public void setBatchSize(int batchSize) {

        if (batchSize > 0) {
            this.batchSize = batchSize;
        }
    }

    public void setWorkerThreads(int workerThreads) {

        if (workerThreads > 0) {
            this.workerThreads = workerThreads;
        }
    }

    public void setLeaseDuration(Duration leaseDuration) {

        if (leaseDuration != null) {
            this.leaseDuration = leaseDuration;
        }
    }

    public void setMaxAttempts(int maxAttempts) {

        if (maxAttempts > 0) {
            this.maxAttempts = maxAttempts;
        }
    }

    public void setInitialBackoff(Duration initialBackoff) {

        if (initialBackoff != null) {
            this.initialBackoff = initialBackoff;
        }
    }

    public void setMaxBackoff(Duration maxBackoff) {

        if (maxBackoff != null) {
            this.maxBackoff = maxBackoff;
        }
    }

    public void setTaskRetentionDays(int taskRetentionDays) {

        if (taskRetentionDays > 0) {
            this.taskRetentionDays = taskRetentionDays;
        }
    }

    public void setBookingRequestRetentionDays(int bookingRequestRetentionDays) {

        if (bookingRequestRetentionDays > 0) {
            this.bookingRequestRetentionDays = bookingRequestRetentionDays;
        }
    }

    public void setRetentionBatchSize(int retentionBatchSize) {

        if (retentionBatchSize > 0) {
            this.retentionBatchSize = retentionBatchSize;
        }
    }
}
