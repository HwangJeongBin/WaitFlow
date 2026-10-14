package com.waitflow.waitlist.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

public record ConditionalWaitlistCreateRequest(
    @NotNull Long userId,
    @NotBlank @Size(max = 100) String serviceName,
    @NotNull OffsetDateTime availableFrom,
    @NotNull OffsetDateTime availableUntil
) {

    @AssertTrue(message = "availableFrom must be before availableUntil")
    public boolean isAvailabilityRangeValid() {
        return availableFrom == null
            || availableUntil == null
            || availableFrom.isBefore(availableUntil);
    }
}
