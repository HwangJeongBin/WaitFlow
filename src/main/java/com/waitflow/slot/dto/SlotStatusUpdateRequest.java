package com.waitflow.slot.dto;

import com.waitflow.slot.domain.SlotStatus;
import jakarta.validation.constraints.NotNull;

public record SlotStatusUpdateRequest(
    @NotNull SlotStatus status
) {
}

