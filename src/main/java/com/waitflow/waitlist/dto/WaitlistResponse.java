package com.waitflow.waitlist.dto;

import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.domain.WaitlistType;
import java.time.OffsetDateTime;

public record WaitlistResponse(
    long waitlistId,
    long userId,
    WaitlistType type,
    Long slotId,
    String serviceName,
    OffsetDateTime availableFrom,
    OffsetDateTime availableUntil,
    Long matchedSlotId,
    WaitlistStatus status,
    OffsetDateTime createdAt,
    OffsetDateTime notifiedAt
) {

    public static WaitlistResponse from(Waitlist waitlist) {
        return new WaitlistResponse(
            waitlist.getId(),
            waitlist.getUserId(),
            waitlist.getType(),
            waitlist.getSlotId(),
            waitlist.getServiceName(),
            waitlist.getAvailableFrom(),
            waitlist.getAvailableUntil(),
            waitlist.getMatchedSlotId(),
            waitlist.getStatus(),
            waitlist.getCreatedAt(),
            waitlist.getNotifiedAt()
        );
    }
}

