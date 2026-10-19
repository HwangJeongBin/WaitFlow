package com.waitflow.notification.delivery;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ClaimedNotificationDelivery(
    long id,
    UUID claimToken,
    UUID eventId,
    long waitlistId,
    long userId,
    long slotId,
    int attempt,
    OffsetDateTime occurredAt
) {

    static ClaimedNotificationDelivery from(NotificationDelivery delivery) {
        return new ClaimedNotificationDelivery(
            delivery.getId(),
            delivery.getClaimToken(),
            delivery.getEventId(),
            delivery.getWaitlistId(),
            delivery.getUserId(),
            delivery.getSlotId(),
            delivery.getAttempts(),
            delivery.getOccurredAt()
        );
    }
}
