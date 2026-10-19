package com.waitflow.notification.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.repository.WaitlistRepository;
import jakarta.persistence.EntityManager;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = "waitflow.notification.delivery.scheduling-enabled=false")
@Sql(statements = {
    "DELETE FROM notification_deliveries",
    "DELETE FROM notification_inbox",
    "DELETE FROM reservation_idempotency_keys",
    "DELETE FROM waitlists",
    "DELETE FROM reservations"
})
class NotificationDeliveryWorkerIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private NotificationDeliveryRepository deliveryRepository;

    @Autowired
    private NotificationDeliveryClaimService claimService;

    @Autowired
    private NotificationDeliveryResultService resultService;

    @Autowired
    private NotificationDeliveryRecoveryService recoveryService;

    @Autowired
    private WaitlistRepository waitlistRepository;

    @Autowired
    private EntityManager entityManager;

    @Test
    void claimsAndMarksDeliverySentInSeparateTransactions() {
        NotificationDelivery delivery = savePendingDelivery();

        List<ClaimedNotificationDelivery> claimed = claimService.claimDue();

        assertThat(claimed).hasSize(1);
        NotificationDelivery processing = reload(delivery.getId());
        assertThat(processing.getStatus()).isEqualTo(NotificationDeliveryStatus.PROCESSING);
        assertThat(processing.getAttempts()).isEqualTo(1);
        assertThat(processing.getClaimToken()).isEqualTo(claimed.getFirst().claimToken());

        assertThat(resultService.markSent(claimed.getFirst()))
            .isEqualTo(NotificationDeliveryResult.SENT);
        NotificationDelivery sent = reload(delivery.getId());
        assertThat(sent.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
        assertThat(sent.getSentAt()).isNotNull();
        assertThat(sent.getClaimToken()).isNull();
    }

    @Test
    void expiredLeaseRejectsLateWorkerResult() {
        NotificationDelivery delivery = savePendingDelivery();
        UUID expiredToken = UUID.randomUUID();
        delivery.claim(
            expiredToken,
            OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1)
        );
        deliveryRepository.saveAndFlush(delivery);
        ClaimedNotificationDelivery stale = ClaimedNotificationDelivery.from(delivery);

        assertThat(recoveryService.recoverExpired()).isEqualTo(1);
        assertThat(resultService.markSent(stale)).isEqualTo(NotificationDeliveryResult.STALE);

        NotificationDelivery recovered = reload(delivery.getId());
        assertThat(recovered.getStatus()).isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(recovered.getClaimToken()).isNull();
    }

    private NotificationDelivery savePendingDelivery() {
        Waitlist waitlist = waitlistRepository.saveAndFlush(Waitlist.create(1L, 1L));
        return deliveryRepository.saveAndFlush(NotificationDelivery.pending(
            UUID.randomUUID(),
            waitlist.getId(),
            waitlist.getUserId(),
            1L,
            OffsetDateTime.parse("2026-10-19T04:30:00Z")
        ));
    }

    private NotificationDelivery reload(long deliveryId) {
        entityManager.clear();
        return deliveryRepository.findById(deliveryId).orElseThrow();
    }
}
