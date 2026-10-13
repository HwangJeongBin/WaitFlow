package com.waitflow.waitlist.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record WaitlistCreateRequest(
    @NotNull @Positive Long userId
) {
}

