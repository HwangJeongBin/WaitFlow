package com.waitflow.reservation.dto;

import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.slot.domain.Slot;
import com.waitflow.user.domain.User;
import java.time.OffsetDateTime;

public record AdminReservationResponse(
    long reservationId,
    long userId,
    String userName,
    long slotId,
    String serviceName,
    OffsetDateTime startAt,
    OffsetDateTime endAt,
    ReservationStatus status,
    OffsetDateTime createdAt,
    OffsetDateTime canceledAt
) {

    public static AdminReservationResponse from(
        Reservation reservation,
        User user,
        Slot slot
    ) {
        if (user == null || slot == null) {
            throw new IllegalStateException("Reservation user and slot must exist");
        }
        return new AdminReservationResponse(
            reservation.getId(),
            reservation.getUserId(),
            user.getName(),
            reservation.getSlotId(),
            slot.getServiceName(),
            slot.getStartAt(),
            slot.getEndAt(),
            reservation.getStatus(),
            reservation.getCreatedAt(),
            reservation.getCanceledAt()
        );
    }
}
