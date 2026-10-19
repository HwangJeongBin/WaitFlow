package com.waitflow.reservation.event;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

public record ReservationCanceledEvent(
    UUID eventId,
    Long slotId,
    OffsetDateTime occurredAt
) {

    public static ReservationCanceledEvent create(long slotId) {
        return new ReservationCanceledEvent(
            UUID.randomUUID(),
            slotId,
            OffsetDateTime.now(ZoneOffset.UTC)
        );
    }
}
