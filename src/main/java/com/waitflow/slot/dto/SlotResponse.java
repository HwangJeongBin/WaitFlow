package com.waitflow.slot.dto;

import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.domain.SlotStatus;
import java.time.OffsetDateTime;

public record SlotResponse(
    long slotId,
    String serviceName,
    OffsetDateTime startAt,
    OffsetDateTime endAt,
    int capacity,
    int remainingCapacity,
    boolean available,
    SlotStatus status
) {

    public static SlotResponse from(Slot slot) {
        return new SlotResponse(
            slot.getId(),
            slot.getServiceName(),
            slot.getStartAt(),
            slot.getEndAt(),
            slot.getCapacity(),
            slot.getRemainingCapacity(),
            slot.isAvailable(),
            slot.getStatus()
        );
    }
}

