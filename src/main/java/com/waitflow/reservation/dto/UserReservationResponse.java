package com.waitflow.reservation.dto;

import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.slot.domain.Slot;
import java.time.OffsetDateTime;

public record UserReservationResponse(
    long reservationId,
    long slotId,
    long userId,
    ReservationStatus status,
    OffsetDateTime createdAt,
    OffsetDateTime canceledAt,
    String serviceName,
    OffsetDateTime startAt,
    OffsetDateTime endAt
) {

    public static UserReservationResponse from(Reservation reservation, Slot slot) {
        if (slot == null) {
            throw new IllegalStateException("Reservation slot must exist");
        }
        return new UserReservationResponse(
            reservation.getId(),
            reservation.getSlotId(),
            reservation.getUserId(),
            reservation.getStatus(),
            reservation.getCreatedAt(),
            reservation.getCanceledAt(),
            slot.getServiceName(),
            slot.getStartAt(),
            slot.getEndAt()
        );
    }
}
