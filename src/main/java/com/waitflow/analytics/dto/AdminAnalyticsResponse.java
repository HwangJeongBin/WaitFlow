package com.waitflow.analytics.dto;

import java.time.OffsetDateTime;

public record AdminAnalyticsResponse(
    OffsetDateTime generatedAt,
    long upcomingSlots,
    long openSlots,
    long totalCapacity,
    long reservedSeats,
    double occupancyRate,
    long activeReservations,
    long activeWaitlists,
    long notifiedWaitlists,
    long convertedWaitlists,
    long canceledWaitlists,
    long resolvedWaitlists,
    double waitlistConversionRate
) {
}
