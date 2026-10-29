package com.waitflow.slot.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

public record SlotCreateRequest(
    @NotBlank @Size(max = 100) String serviceName,
    @NotNull @Future OffsetDateTime startAt,
    @NotNull @Future OffsetDateTime endAt,
    @Min(1) @Max(1000) int capacity
) {

    @AssertTrue
    public boolean isTimeRangeValid() {
        return startAt != null && endAt != null && startAt.isBefore(endAt);
    }
}

