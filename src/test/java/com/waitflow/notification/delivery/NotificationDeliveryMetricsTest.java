package com.waitflow.notification.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class NotificationDeliveryMetricsTest {

    @Test
    void exposesBacklogGaugesAndBoundedAttemptTags() {
        NotificationDeliveryRepository repository = mock(
            NotificationDeliveryRepository.class
        );
        when(repository.countByStatus(NotificationDeliveryStatus.PENDING)).thenReturn(3L);
        when(repository.countByStatus(NotificationDeliveryStatus.PROCESSING)).thenReturn(2L);
        when(repository.countExpiredProcessing()).thenReturn(1L);
        when(repository.findOldestCreatedAtByStatus(NotificationDeliveryStatus.PENDING))
            .thenReturn(Optional.of(
                OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(10)
            ));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        NotificationDeliveryMetrics metrics = new NotificationDeliveryMetrics(
            repository,
            registry
        );

        metrics.recordAttempt(
            NotificationDeliveryResult.RETRY_SCHEDULED,
            "http_5xx",
            Duration.ofMillis(125)
        );

        assertThat(registry.get("waitflow.notification.delivery.pending").gauge().value())
            .isEqualTo(3.0);
        assertThat(registry.get("waitflow.notification.delivery.processing").gauge().value())
            .isEqualTo(2.0);
        assertThat(registry.get("waitflow.notification.delivery.expired").gauge().value())
            .isEqualTo(1.0);
        assertThat(registry.get(
            "waitflow.notification.delivery.oldest.pending.age.seconds"
        ).gauge().value()).isBetween(9.0, 11.0);
        assertThat(registry.get("waitflow.notification.delivery.attempts")
            .tags("outcome", "retry", "reason", "http_5xx")
            .counter()
            .count()).isEqualTo(1.0);
        assertThat(registry.get("waitflow.notification.delivery.duration")
            .tag("outcome", "retry")
            .timer()
            .totalTime(java.util.concurrent.TimeUnit.MILLISECONDS))
            .isEqualTo(125.0);
    }
}
