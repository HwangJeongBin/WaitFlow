package com.waitflow.notification.delivery;

import java.time.OffsetDateTime;
import java.util.UUID;

public record WebhookNotificationRequest(
    int version,
    String type,
    long deliveryId,
    UUID eventId,
    long waitlistId,
    long userId,
    long slotId,
    OffsetDateTime occurredAt
) {

    public static final int CURRENT_VERSION = 1;
    public static final String VACANCY_AVAILABLE = "VACANCY_AVAILABLE";

    static WebhookNotificationRequest from(ClaimedNotificationDelivery delivery) {
        return new WebhookNotificationRequest(
            CURRENT_VERSION,
            VACANCY_AVAILABLE,
            delivery.id(),
            delivery.eventId(),
            delivery.waitlistId(),
            delivery.userId(),
            delivery.slotId(),
            delivery.occurredAt()
        );
    }
}
