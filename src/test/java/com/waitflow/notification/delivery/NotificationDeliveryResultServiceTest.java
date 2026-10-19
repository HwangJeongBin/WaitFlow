package com.waitflow.notification.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class NotificationDeliveryResultServiceTest {

    private final NotificationDeliveryRepository repository = mock(
        NotificationDeliveryRepository.class
    );
    private final NotificationDeliveryResultService service =
        new NotificationDeliveryResultService(
            repository,
            5,
            Duration.ofSeconds(1),
            Duration.ofMinutes(1)
        );

    @Test
    void schedulesRetryWithExponentialDelay() {
        ClaimedNotificationDelivery delivery = claimed(2);
        when(repository.scheduleRetry(
            eq(delivery.id()),
            eq(delivery.claimToken()),
            any(),
            eq("temporary failure")
        )).thenReturn(1);
        OffsetDateTime before = OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(1);

        NotificationDeliveryResult result = service.recordFailure(
            delivery,
            true,
            "temporary failure"
        );

        ArgumentCaptor<OffsetDateTime> retryAt = ArgumentCaptor.forClass(
            OffsetDateTime.class
        );
        verify(repository).scheduleRetry(
            eq(delivery.id()),
            eq(delivery.claimToken()),
            retryAt.capture(),
            eq("temporary failure")
        );
        assertThat(result).isEqualTo(NotificationDeliveryResult.RETRY_SCHEDULED);
        assertThat(retryAt.getValue()).isAfter(before);
    }

    @Test
    void failsImmediatelyForPermanentFailure() {
        ClaimedNotificationDelivery delivery = claimed(1);
        when(repository.markFailed(
            delivery.id(),
            delivery.claimToken(),
            "bad request"
        )).thenReturn(1);

        NotificationDeliveryResult result = service.recordFailure(
            delivery,
            false,
            "bad request"
        );

        assertThat(result).isEqualTo(NotificationDeliveryResult.FAILED);
    }

    @Test
    void failsRetryableDeliveryAtMaximumAttempt() {
        ClaimedNotificationDelivery delivery = claimed(5);
        when(repository.markFailed(
            delivery.id(),
            delivery.claimToken(),
            "still unavailable"
        )).thenReturn(1);

        NotificationDeliveryResult result = service.recordFailure(
            delivery,
            true,
            "still unavailable"
        );

        assertThat(result).isEqualTo(NotificationDeliveryResult.FAILED);
    }

    private ClaimedNotificationDelivery claimed(int attempt) {
        return new ClaimedNotificationDelivery(
            100L,
            UUID.randomUUID(),
            UUID.randomUUID(),
            10L,
            20L,
            30L,
            attempt,
            OffsetDateTime.parse("2026-10-19T04:30:00Z")
        );
    }
}
