package com.waitflow.slot.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

public record SlotCapacityUpdateRequest(
    @Min(1) @Max(1000) int capacity
) {
}

