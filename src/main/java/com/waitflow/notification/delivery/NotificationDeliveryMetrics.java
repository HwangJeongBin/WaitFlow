package com.waitflow.notification.delivery;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    name = "waitflow.notification.delivery.enabled",
    havingValue = "true"
)
public class NotificationDeliveryMetrics {

    private static final Logger log = LoggerFactory.getLogger(
        NotificationDeliveryMetrics.class
    );

    private final NotificationDeliveryRepository deliveryRepository;
    private final MeterRegistry meterRegistry;

    public NotificationDeliveryMetrics(
        NotificationDeliveryRepository deliveryRepository,
        MeterRegistry meterRegistry
    ) {
        this.deliveryRepository = deliveryRepository;
        this.meterRegistry = meterRegistry;
        Gauge.builder(
            "waitflow.notification.delivery.pending",
            this,
            metrics -> metrics.count(NotificationDeliveryStatus.PENDING)
        )
            .description("Number of pending notification deliveries")
            .register(meterRegistry);
        Gauge.builder(
            "waitflow.notification.delivery.processing",
            this,
            metrics -> metrics.count(NotificationDeliveryStatus.PROCESSING)
        )
            .description("Number of processing notification deliveries")
            .register(meterRegistry);
        Gauge.builder(
            "waitflow.notification.delivery.expired",
            this,
            NotificationDeliveryMetrics::expired
        )
            .description("Number of notification deliveries with an expired lease")
            .register(meterRegistry);
        Gauge.builder(
            "waitflow.notification.delivery.oldest.pending.age.seconds",
            this,
            NotificationDeliveryMetrics::oldestPendingAgeSeconds
        )
            .description("Age of the oldest pending notification delivery")
            .baseUnit("seconds")
            .register(meterRegistry);
    }

    public void recordAttempt(
        NotificationDeliveryResult result,
        String reason,
        Duration duration
    ) {
        String outcome = outcome(result);
        Counter.builder("waitflow.notification.delivery.attempts")
            .description("Notification provider attempt results")
            .tags("outcome", outcome, "reason", reason)
            .register(meterRegistry)
            .increment();
        Timer.builder("waitflow.notification.delivery.duration")
            .description("Notification provider attempt duration")
            .tag("outcome", outcome)
            .publishPercentileHistogram()
            .register(meterRegistry)
            .record(duration.toNanos(), TimeUnit.NANOSECONDS);
    }

    private String outcome(NotificationDeliveryResult result) {
        return switch (result) {
            case SENT -> "sent";
            case RETRY_SCHEDULED -> "retry";
            case FAILED -> "failed";
            case STALE -> "stale";
        };
    }

    private double count(NotificationDeliveryStatus status) {
        try {
            return deliveryRepository.countByStatus(status);
        } catch (DataAccessException exception) {
            log.debug("Failed to count notification deliveries: status={}", status, exception);
            return Double.NaN;
        }
    }

    private double expired() {
        try {
            return deliveryRepository.countExpiredProcessing();
        } catch (DataAccessException exception) {
            log.debug("Failed to count expired notification delivery leases", exception);
            return Double.NaN;
        }
    }

    private double oldestPendingAgeSeconds() {
        try {
            return deliveryRepository.findOldestCreatedAtByStatus(
                NotificationDeliveryStatus.PENDING
            )
                .map(createdAt -> Duration.between(
                    createdAt,
                    OffsetDateTime.now(ZoneOffset.UTC)
                ).toSeconds())
                .map(age -> Math.max(age, 0))
                .orElse(0L);
        } catch (DataAccessException exception) {
            log.debug("Failed to measure oldest pending delivery age", exception);
            return Double.NaN;
        }
    }
}
