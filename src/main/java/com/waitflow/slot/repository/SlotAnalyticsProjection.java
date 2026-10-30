package com.waitflow.slot.repository;

public interface SlotAnalyticsProjection {

    long getUpcomingSlots();

    long getOpenSlots();

    long getTotalCapacity();

    long getReservedSeats();
}
