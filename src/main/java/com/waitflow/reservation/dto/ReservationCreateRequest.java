package com.waitflow.reservation.dto;

import jakarta.validation.constraints.Positive;

public record ReservationCreateRequest(
    @Positive Long waitlistId
) {
}

