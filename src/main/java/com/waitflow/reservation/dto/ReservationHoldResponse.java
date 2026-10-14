package com.waitflow.reservation.dto;

import com.waitflow.reservation.domain.ReservationHold;
import java.time.OffsetDateTime;

public record ReservationHoldResponse(
    String holdId,
    long slotId,
    long userId,
    String status,
    OffsetDateTime expiresAt
) {

    public static ReservationHoldResponse from(ReservationHold hold) {
        return new ReservationHoldResponse(
            hold.holdId(),
            hold.slotId(),
            hold.userId(),
            "HELD",
            hold.expiresAt()
        );
    }
}
