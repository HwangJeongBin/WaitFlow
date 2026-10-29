package com.waitflow.waitlist.dto;

import com.waitflow.slot.domain.Slot;
import com.waitflow.user.domain.User;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.domain.WaitlistType;
import java.time.OffsetDateTime;

public record AdminWaitlistResponse(
    long waitlistId,
    long userId,
    String userName,
    WaitlistType type,
    WaitlistStatus status,
    Long slotId,
    String serviceName,
    OffsetDateTime availableFrom,
    OffsetDateTime availableUntil,
    Long matchedSlotId,
    OffsetDateTime matchedStartAt,
    OffsetDateTime matchedEndAt,
    OffsetDateTime createdAt,
    OffsetDateTime notifiedAt
) {

    public static AdminWaitlistResponse from(
        Waitlist waitlist,
        User user,
        Slot requestedSlot,
        Slot matchedSlot
    ) {
        if (user == null) {
            throw new IllegalStateException("Waitlist user must exist");
        }
        if (waitlist.getType() == WaitlistType.SLOT && requestedSlot == null) {
            throw new IllegalStateException("Slot waitlist target must exist");
        }
        String serviceName = waitlist.getType() == WaitlistType.CONDITION
            ? waitlist.getServiceName()
            : requestedSlot.getServiceName();
        OffsetDateTime availableFrom = waitlist.getType() == WaitlistType.CONDITION
            ? waitlist.getAvailableFrom()
            : requestedSlot.getStartAt();
        OffsetDateTime availableUntil = waitlist.getType() == WaitlistType.CONDITION
            ? waitlist.getAvailableUntil()
            : requestedSlot.getEndAt();

        return new AdminWaitlistResponse(
            waitlist.getId(),
            waitlist.getUserId(),
            user.getName(),
            waitlist.getType(),
            waitlist.getStatus(),
            waitlist.getSlotId(),
            serviceName,
            availableFrom,
            availableUntil,
            waitlist.getMatchedSlotId(),
            matchedSlot == null ? null : matchedSlot.getStartAt(),
            matchedSlot == null ? null : matchedSlot.getEndAt(),
            waitlist.getCreatedAt(),
            waitlist.getNotifiedAt()
        );
    }
}
