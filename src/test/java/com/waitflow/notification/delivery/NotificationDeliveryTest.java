package com.waitflow.notification.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class NotificationDeliveryTest {

    private static final OffsetDateTime OCCURRED_AT = OffsetDateTime.parse(
        "2026-10-19T04:30:00Z"
    );

    @Test
    void transitionsFromPendingToProcessingAndSent() {
        NotificationDelivery delivery = delivery();
        UUID token = UUID.randomUUID();

        delivery.claim(token, OCCURRED_AT.plusSeconds(30));
        delivery.markSent(token);

        assertThat(delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
        assertThat(delivery.getAttempts()).isEqualTo(1);
        assertThat(delivery.getSentAt()).isNotNull();
        assertThat(delivery.getClaimToken()).isNull();
        assertThat(delivery.getLeaseUntil()).isNull();
    }

    @Test
    void retriesWithTruncatedErrorAndCanBeClaimedAgain() {
        NotificationDelivery delivery = delivery();
        UUID firstToken = UUID.randomUUID();
        OffsetDateTime retryAt = OCCURRED_AT.plusMinutes(1);

        delivery.claim(firstToken, OCCURRED_AT.plusSeconds(30));
        delivery.scheduleRetry(firstToken, retryAt, "x".repeat(600));
        delivery.claim(UUID.randomUUID(), OCCURRED_AT.plusMinutes(2));

        assertThat(delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.PROCESSING);
        assertThat(delivery.getAttempts()).isEqualTo(2);
        assertThat(delivery.getNextAttemptAt()).isEqualTo(retryAt);
        assertThat(delivery.getLastError()).hasSize(500);
    }

    @Test
    void rejectsResultFromAWorkerWithTheWrongClaimToken() {
        NotificationDelivery delivery = delivery();
        delivery.claim(UUID.randomUUID(), OCCURRED_AT.plusSeconds(30));

        assertThatThrownBy(() -> delivery.markFailed(UUID.randomUUID(), "failure"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("claim token");
        assertThat(delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.PROCESSING);
    }

    @Test
    void failedDeliveryIsTerminal() {
        NotificationDelivery delivery = delivery();
        UUID token = UUID.randomUUID();
        delivery.claim(token, OCCURRED_AT.plusSeconds(30));
        delivery.markFailed(token, "invalid request");

        assertThat(delivery.getStatus()).isEqualTo(NotificationDeliveryStatus.FAILED);
        assertThat(delivery.getFailedAt()).isNotNull();
        assertThatThrownBy(() -> delivery.claim(
            UUID.randomUUID(),
            OCCURRED_AT.plusMinutes(1)
        )).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void recoversAnExpiredLeaseForRetry() {
        NotificationDelivery delivery = delivery();
        delivery.claim(UUID.randomUUID(), OCCURRED_AT.minusSeconds(1));

        NotificationDeliveryStatus recovered = delivery.recoverExpired(OCCURRED_AT, 5);

        assertThat(recovered).isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(delivery.getNextAttemptAt()).isEqualTo(OCCURRED_AT);
        assertThat(delivery.getClaimToken()).isNull();
        assertThat(delivery.getLastError()).contains("lease expired");
    }

    @Test
    void failsAnExpiredLeaseAtTheMaximumAttempt() {
        NotificationDelivery delivery = delivery();
        for (int attempt = 1; attempt <= 5; attempt++) {
            UUID token = UUID.randomUUID();
            delivery.claim(token, OCCURRED_AT.minusSeconds(1));
            if (attempt < 5) {
                delivery.scheduleRetry(token, OCCURRED_AT, "retry");
            }
        }

        NotificationDeliveryStatus recovered = delivery.recoverExpired(OCCURRED_AT, 5);

        assertThat(recovered).isEqualTo(NotificationDeliveryStatus.FAILED);
        assertThat(delivery.getFailedAt()).isEqualTo(OCCURRED_AT);
    }

    private NotificationDelivery delivery() {
        return NotificationDelivery.pending(
            UUID.randomUUID(),
            10L,
            20L,
            30L,
            OCCURRED_AT
        );
    }
}
