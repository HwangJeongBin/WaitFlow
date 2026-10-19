package com.waitflow.notification.messaging;

import com.waitflow.reservation.event.ReservationCanceledEvent;
import java.time.OffsetDateTime;
import java.util.UUID;

public record VacancyNotificationMessage(
    int version,
    UUID eventId,
    Long slotId,
    OffsetDateTime occurredAt
) {

    public static final int CURRENT_VERSION = 1;

    public VacancyNotificationMessage {
        if (eventId == null || slotId == null || occurredAt == null) {
            throw new IllegalArgumentException("Vacancy notification fields are required");
        }
    }

    public static VacancyNotificationMessage from(ReservationCanceledEvent event) {
        return new VacancyNotificationMessage(
            CURRENT_VERSION,
            event.eventId(),
            event.slotId(),
            event.occurredAt()
        );
    }

    public void requireSupportedVersion() {
        if (version != CURRENT_VERSION) {
            throw new IllegalArgumentException(
                "Unsupported vacancy notification version: " + version
            );
        }
    }
}
