package com.waitflow.notification.delivery;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    name = {
        "waitflow.notification.delivery.enabled",
        "waitflow.notification.delivery.scheduling-enabled"
    },
    havingValue = "true",
    matchIfMissing = false
)
public class NotificationDeliveryJob {

    private static final Logger log = LoggerFactory.getLogger(NotificationDeliveryJob.class);

    private final NotificationDeliveryClaimService claimService;
    private final NotificationDeliveryResultService resultService;
    private final NotificationDeliveryRecoveryService recoveryService;
    private final NotificationProvider notificationProvider;
    private final NotificationDeliveryMetrics metrics;

    public NotificationDeliveryJob(
        NotificationDeliveryClaimService claimService,
        NotificationDeliveryResultService resultService,
        NotificationDeliveryRecoveryService recoveryService,
        NotificationProvider notificationProvider,
        NotificationDeliveryMetrics metrics
    ) {
        this.claimService = claimService;
        this.resultService = resultService;
        this.recoveryService = recoveryService;
        this.notificationProvider = notificationProvider;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${waitflow.notification.delivery.poll-interval:1s}")
    public void processPending() {
        int recovered = recoveryService.recoverExpired();
        if (recovered > 0) {
            log.warn("Recovered {} expired notification delivery leases", recovered);
        }
        List<ClaimedNotificationDelivery> deliveries = claimService.claimDue();
        deliverConcurrently(deliveries);
    }

    private void deliverConcurrently(List<ClaimedNotificationDelivery> deliveries) {
        if (deliveries.isEmpty()) {
            return;
        }
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Void>> tasks = deliveries.stream()
                .<Callable<Void>>map(delivery -> () -> {
                    deliver(delivery);
                    return null;
                })
                .toList();
            for (Future<Void> future : executor.invokeAll(tasks)) {
                await(future);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            log.warn("Notification delivery batch was interrupted", exception);
        }
    }

    private void await(Future<Void> future) {
        try {
            future.get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException exception) {
            log.error("Notification delivery worker failed unexpectedly", exception.getCause());
        }
    }

    private void deliver(ClaimedNotificationDelivery delivery) {
        long startedAt = System.nanoTime();
        try {
            notificationProvider.send(delivery);
        } catch (NotificationProviderException exception) {
            recordFailure(
                delivery,
                exception.isRetryable(),
                exception.getMessage(),
                exception.getReason(),
                startedAt
            );
            return;
        } catch (RuntimeException exception) {
            recordFailure(delivery, true, exception.getMessage(), "internal", startedAt);
            return;
        }

        NotificationDeliveryResult result;
        try {
            result = resultService.markSent(delivery);
        } catch (RuntimeException exception) {
            metrics.recordAttempt(
                NotificationDeliveryResult.STALE,
                "internal",
                elapsed(startedAt)
            );
            throw exception;
        }
        metrics.recordAttempt(result, "none", elapsed(startedAt));
        if (result == NotificationDeliveryResult.STALE) {
            log.warn(
                "Ignored stale notification delivery success: deliveryId={}",
                delivery.id()
            );
        }
    }

    private void recordFailure(
        ClaimedNotificationDelivery delivery,
        boolean retryable,
        String error,
        String reason,
        long startedAt
    ) {
        NotificationDeliveryResult result;
        try {
            result = resultService.recordFailure(delivery, retryable, error);
        } catch (RuntimeException exception) {
            metrics.recordAttempt(
                NotificationDeliveryResult.STALE,
                "internal",
                elapsed(startedAt)
            );
            throw exception;
        }
        metrics.recordAttempt(result, reason, elapsed(startedAt));
        log.warn(
            "Notification delivery failed: deliveryId={}, attempt={}, reason={}, result={}",
            delivery.id(),
            delivery.attempt(),
            reason,
            result
        );
    }

    private Duration elapsed(long startedAt) {
        return Duration.ofNanos(System.nanoTime() - startedAt);
    }
}
