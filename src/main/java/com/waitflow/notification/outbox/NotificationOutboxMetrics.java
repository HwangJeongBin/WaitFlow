package com.waitflow.notification.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "waitflow.notification.mq-enabled", havingValue = "true")
public class NotificationOutboxMetrics {

    private static final Logger log = LoggerFactory.getLogger(NotificationOutboxMetrics.class);

    /** 작업자가 가져간 이벤트도 아직 발행 완료가 아니므로 적체에 포함한다. */
    private static final Set<NotificationOutboxStatus> UNPUBLISHED = Set.of(
        NotificationOutboxStatus.PENDING,
        NotificationOutboxStatus.PUBLISHING
    );

    private final NotificationOutboxRepository outboxRepository;

    public NotificationOutboxMetrics(
        NotificationOutboxRepository outboxRepository,
        MeterRegistry meterRegistry
    ) {
        this.outboxRepository = outboxRepository;
        Gauge.builder("waitflow.notification.outbox.pending", this, metrics -> metrics.count(UNPUBLISHED))
            .description("Number of notification outbox events not yet published")
            .register(meterRegistry);
        Gauge.builder(
            "waitflow.notification.outbox.publishing",
            this,
            metrics -> metrics.count(Set.of(NotificationOutboxStatus.PUBLISHING))
        )
            .description("Number of notification outbox events claimed by a publisher")
            .register(meterRegistry);
        Gauge.builder(
            "waitflow.notification.outbox.oldest.age.seconds",
            this,
            metrics -> metrics.oldestUnpublishedAgeSeconds()
        )
            .description("Age of the oldest notification outbox event not yet published")
            .baseUnit("seconds")
            .register(meterRegistry);
    }

    private double count(Set<NotificationOutboxStatus> statuses) {
        try {
            return outboxRepository.countByStatusIn(statuses);
        } catch (DataAccessException exception) {
            log.debug("Failed to count notification outbox events", exception);
            return Double.NaN;
        }
    }

    private double oldestUnpublishedAgeSeconds() {
        try {
            return outboxRepository.findOldestCreatedAtByStatusIn(UNPUBLISHED)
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
