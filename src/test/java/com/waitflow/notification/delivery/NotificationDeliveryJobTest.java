package com.waitflow.notification.delivery;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class NotificationDeliveryJobTest {

    private final NotificationDeliveryClaimService claimService = mock(
        NotificationDeliveryClaimService.class
    );
    private final NotificationDeliveryResultService resultService = mock(
        NotificationDeliveryResultService.class
    );
    private final NotificationDeliveryRecoveryService recoveryService = mock(
        NotificationDeliveryRecoveryService.class
    );
    private final NotificationProvider provider = mock(NotificationProvider.class);
    private final NotificationDeliveryMetrics metrics = mock(
        NotificationDeliveryMetrics.class
    );
    private final NotificationDeliveryJob job = new NotificationDeliveryJob(
        claimService,
        resultService,
        recoveryService,
        provider,
        metrics
    );

    @Test
    void sendsClaimedDeliveryAndRecordsSuccess() {
        ClaimedNotificationDelivery delivery = claimed();
        when(claimService.claimDue()).thenReturn(List.of(delivery));
        when(resultService.markSent(delivery)).thenReturn(NotificationDeliveryResult.SENT);

        job.processPending();

        verify(recoveryService).recoverExpired();
        verify(provider).send(delivery);
        verify(resultService).markSent(delivery);
        verify(metrics).recordAttempt(
            eq(NotificationDeliveryResult.SENT),
            eq("none"),
            any()
        );
    }

    @Test
    void schedulesRetryForRetryableProviderFailure() {
        ClaimedNotificationDelivery delivery = claimed();
        when(claimService.claimDue()).thenReturn(List.of(delivery));
        when(resultService.recordFailure(
            delivery,
            true,
            "server unavailable"
        )).thenReturn(NotificationDeliveryResult.RETRY_SCHEDULED);
        org.mockito.Mockito.doThrow(new NotificationProviderException(
            "server unavailable",
            true,
            "http_5xx"
        )).when(provider).send(delivery);

        job.processPending();

        verify(resultService).recordFailure(delivery, true, "server unavailable");
        verify(metrics).recordAttempt(
            eq(NotificationDeliveryResult.RETRY_SCHEDULED),
            eq("http_5xx"),
            any()
        );
    }

    private ClaimedNotificationDelivery claimed() {
        return new ClaimedNotificationDelivery(
            100L,
            UUID.randomUUID(),
            UUID.randomUUID(),
            10L,
            20L,
            30L,
            1,
            OffsetDateTime.parse("2026-10-19T04:30:00Z")
        );
    }
}
