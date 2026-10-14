package com.waitflow.reservation.domain;

import java.time.OffsetDateTime;

public record ReservationHold(
    String holdId,
    long slotId,
    long userId,
    OffsetDateTime expiresAt
) {
}
