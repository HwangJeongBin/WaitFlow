package com.waitflow.notification.outbox;

import com.waitflow.notification.messaging.VacancyNotificationMessage;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationOutboxClaimService {

    private final NotificationOutboxRepository outboxRepository;
    private final int batchSize;
    private final Duration leaseDuration;

    public NotificationOutboxClaimService(
        NotificationOutboxRepository outboxRepository,
        @Value("${waitflow.notification.outbox.batch-size:100}") int batchSize,
        @Value("${waitflow.notification.outbox.lease-duration:3m}") Duration leaseDuration
    ) {
        this.outboxRepository = outboxRepository;
        this.batchSize = batchSize;
        this.leaseDuration = leaseDuration;
    }

    @Transactional
    public NotificationOutboxClaim claimDue() {
        int recovered = outboxRepository.recoverExpiredLeases(batchSize);
        UUID claimToken = UUID.randomUUID();
        List<NotificationOutboxClaim.Item> items =
            outboxRepository.findDueForUpdate(batchSize).stream()
                .map(event -> new NotificationOutboxClaim.Item(
                    event.getId(),
                    event.getAttempts(),
                    new VacancyNotificationMessage(
                        VacancyNotificationMessage.CURRENT_VERSION,
                        event.getEventId(),
                        event.getSlotId(),
                        event.getOccurredAt()
                    )
                ))
                .toList();
        if (!items.isEmpty()) {
            outboxRepository.claim(
                items.stream().map(NotificationOutboxClaim.Item::id).toList(),
                claimToken,
                leaseDuration.toMillis()
            );
        }
        return new NotificationOutboxClaim(claimToken, items, recovered);
    }
}
