package com.waitflow.reservation.dto;

import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;

public record ReservationResponse(
    long reservationId,
    long slotId,
    long userId,
    ReservationStatus status
) {

    public static ReservationResponse from(Reservation reservation) {
        return new ReservationResponse(
            reservation.getId(),
            reservation.getSlotId(),
            reservation.getUserId(),
            reservation.getStatus()
        );
    }
}

