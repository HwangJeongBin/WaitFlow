package com.waitflow.reservation.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record ReservationCreateRequest(
    @NotNull @Positive Long userId,
    @Positive Long waitlistId
) {

    public ReservationCreateRequest(Long userId) {
        this(userId, null);
    }
}

