package com.waitflow.notification.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "waitflow.notification.mq-enabled", havingValue = "true")
public class NotificationOutboxMetrics {

    private static final Logger log = LoggerFactory.getLogger(NotificationOutboxMetrics.class);

    private final NotificationOutboxRepository outboxRepository;

    public NotificationOutboxMetrics(
        NotificationOutboxRepository outboxRepository,
        MeterRegistry meterRegistry
    ) {
        this.outboxRepository = outboxRepository;
        Gauge.builder("waitflow.notification.outbox.pending", this, metrics -> metrics.pending())
            .description("Number of pending notification outbox events")
            .register(meterRegistry);
        Gauge.builder(
            "waitflow.notification.outbox.oldest.age.seconds",
            this,
            metrics -> metrics.oldestPendingAgeSeconds()
        )
            .description("Age of the oldest pending notification outbox event")
            .baseUnit("seconds")
            .register(meterRegistry);
    }

    private double pending() {
        try {
            return outboxRepository.countByStatus(NotificationOutboxStatus.PENDING);
        } catch (DataAccessException exception) {
            log.debug("Failed to measure pending notification outbox events", exception);
            return Double.NaN;
        }
    }

    private double oldestPendingAgeSeconds() {
        try {
            return outboxRepository.findOldestCreatedAtByStatus(NotificationOutboxStatus.PENDING)
                .map(createdAt -> Duration.between(
                    createdAt,
                    OffsetDateTime.now(ZoneOffset.UTC)
                ).toSeconds())
                .map(age -> Math.max(age, 0))
                .orElse(0L);
        } catch (DataAccessException exception) {
            log.debug("Failed to measure oldest pending notification outbox age", exception);
            return Double.NaN;
        }
    }
}
