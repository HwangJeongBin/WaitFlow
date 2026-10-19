package com.waitflow.notification.delivery;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationDeliveryResultService {

    private static final int MAX_ERROR_LENGTH = 500;

    private final NotificationDeliveryRepository deliveryRepository;
    private final int maxAttempts;
    private final Duration retryBaseDelay;
    private final Duration retryMaxDelay;

    public NotificationDeliveryResultService(
        NotificationDeliveryRepository deliveryRepository,
        @Value("${waitflow.notification.delivery.max-attempts:5}") int maxAttempts,
        @Value("${waitflow.notification.delivery.retry-base-delay:1s}")
        Duration retryBaseDelay,
        @Value("${waitflow.notification.delivery.retry-max-delay:1m}")
        Duration retryMaxDelay
    ) {
        this.deliveryRepository = deliveryRepository;
        this.maxAttempts = maxAttempts;
        this.retryBaseDelay = retryBaseDelay;
        this.retryMaxDelay = retryMaxDelay;
    }

    @Transactional
    public NotificationDeliveryResult markSent(ClaimedNotificationDelivery delivery) {
        int updated = deliveryRepository.markSent(delivery.id(), delivery.claimToken());
        return updated == 1
            ? NotificationDeliveryResult.SENT
            : NotificationDeliveryResult.STALE;
    }

    @Transactional
    public NotificationDeliveryResult recordFailure(
        ClaimedNotificationDelivery delivery,
        boolean retryable,
        String error
    ) {
        String safeError = truncate(error);
        if (retryable && delivery.attempt() < maxAttempts) {
            OffsetDateTime retryAt = OffsetDateTime.now(ZoneOffset.UTC)
                .plus(retryDelay(delivery.attempt()));
            int updated = deliveryRepository.scheduleRetry(
                delivery.id(),
                delivery.claimToken(),
                retryAt,
                safeError
            );
            return updated == 1
                ? NotificationDeliveryResult.RETRY_SCHEDULED
                : NotificationDeliveryResult.STALE;
        }
        int updated = deliveryRepository.markFailed(
            delivery.id(),
            delivery.claimToken(),
            safeError
        );
        return updated == 1
            ? NotificationDeliveryResult.FAILED
            : NotificationDeliveryResult.STALE;
    }

    private Duration retryDelay(int attempt) {
        long multiplier = 1L << Math.min(Math.max(attempt - 1, 0), 20);
        Duration calculated;
        try {
            calculated = retryBaseDelay.multipliedBy(multiplier);
        } catch (ArithmeticException exception) {
            return retryMaxDelay;
        }
        return calculated.compareTo(retryMaxDelay) > 0 ? retryMaxDelay : calculated;
    }

    private String truncate(String error) {
        if (error == null || error.isBlank()) {
            return "Unknown notification delivery failure";
        }
        return error.substring(0, Math.min(error.length(), MAX_ERROR_LENGTH));
    }
}
