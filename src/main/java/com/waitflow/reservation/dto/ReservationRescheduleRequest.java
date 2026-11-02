package com.waitflow.reservation.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record ReservationRescheduleRequest(
    @NotNull @Positive Long targetSlotId
) {
}
