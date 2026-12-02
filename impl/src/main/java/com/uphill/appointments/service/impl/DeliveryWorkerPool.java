package com.uphill.appointments.service.impl;

import com.uphill.appointments.config.props.DeliveryProperties;
import com.uphill.appointments.service.DeliveryService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.delivery.enabled", havingValue = "true", matchIfMissing = true)
public class DeliveryWorkerPool implements SmartLifecycle {

    private final DeliveryService deliveryService;
    private final DeliveryProperties properties;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ExecutorService executor;

    @Override
    public void start() {

        if (!running.compareAndSet(false, true)) {
            return;
        }

        int threads = properties.getWorkerThreads();
        AtomicInteger counter = new AtomicInteger(1);
        executor = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "delivery-worker-" + counter.getAndIncrement());
            t.setDaemon(true);
            return t;
        });

        for (int i = 0; i < threads; i++) {
            executor.submit(this::runWorkerLoop);
        }
        log.info("Started {} delivery worker thread(s)", threads);
    }

    @Override
    public void stop() {

        if (!running.compareAndSet(true, false)) {
            return;
        }

        if (executor != null) {
            executor.shutdownNow();
            try {
                executor.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {

        return running.get();
    }

    private void runWorkerLoop() {

        while (running.get() && !Thread.currentThread().isInterrupted()) {
            try {
                int processed = deliveryService.processDueTasks();
                if (processed == 0) {
                    Thread.sleep(properties.getPollIntervalMs());
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception ex) {
                log.error("Unexpected error in delivery worker loop", ex);
                try {
                    Thread.sleep(properties.getPollIntervalMs());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }
}
