package com.uphill.appointments.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.uphill.appointments.config.props.DeliveryProperties;
import com.uphill.appointments.service.DeliveryService;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DeliveryWorkerPoolTest {

    @Mock
    private DeliveryService deliveryService;

    @Test
    void startsProcessesTasksHandlesExceptionsAndStopsCleanly() throws Exception {

        DeliveryProperties properties = new DeliveryProperties(
                true, 5, 10, Duration.ofSeconds(30), 3, Duration.ofSeconds(1), Duration.ofSeconds(10),
                1, true, "0 0 3 * * *", 30, 30, 100);
        DeliveryWorkerPool pool = new DeliveryWorkerPool(deliveryService, properties);

        // Stop before start is a no-op
        pool.stop();
        assertThat(pool.isRunning()).isFalse();

        CountDownLatch loopCompleted = new CountDownLatch(1);
        AtomicInteger callCount = new AtomicInteger(0);
        when(deliveryService.processDueTasks()).thenAnswer(invocation -> {
            int n = callCount.incrementAndGet();
            if (n == 1) {
                return 2; // immediate next iteration
            }
            if (n == 2) {
                throw new RuntimeException("transient loop error");
            }
            loopCompleted.countDown();
            return 0; // sleeps pollIntervalMs
        });

        pool.start();
        // Calling start again while running is a no-op
        pool.start();
        assertThat(pool.isRunning()).isTrue();

        assertThat(loopCompleted.await(2, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(20);

        pool.stop();
        assertThat(pool.isRunning()).isFalse();
        verify(deliveryService, atLeastOnce()).processDueTasks();
    }
}
