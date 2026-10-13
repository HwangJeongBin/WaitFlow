package com.waitflow.waitlist.dto;

import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import java.time.OffsetDateTime;

public record WaitlistResponse(
    long waitlistId,
    long userId,
    long slotId,
    WaitlistStatus status,
    OffsetDateTime createdAt,
    OffsetDateTime notifiedAt
) {

    public static WaitlistResponse from(Waitlist waitlist) {
        return new WaitlistResponse(
            waitlist.getId(),
            waitlist.getUserId(),
            waitlist.getSlotId(),
            waitlist.getStatus(),
            waitlist.getCreatedAt(),
            waitlist.getNotifiedAt()
        );
    }
}

