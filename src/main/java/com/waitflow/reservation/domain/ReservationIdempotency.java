package com.waitflow.reservation.domain;

import com.waitflow.reservation.dto.ReservationResponse;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;

@Entity
@Table(name = "reservation_idempotency_keys")
public class ReservationIdempotency {

    @Id
    @Column(name = "idempotency_key", length = 100)
    private String idempotencyKey;

    @Column(name = "slot_id", nullable = false)
    private Long slotId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "waitlist_id")
    private Long waitlistId;

    @Column(name = "reservation_id")
    private Long reservationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ReservationIdempotencyStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "completed_at")
    private OffsetDateTime completedAt;

    protected ReservationIdempotency() {
    }

    public boolean matches(
        long requestedSlotId,
        long requestedUserId,
        Long requestedWaitlistId
    ) {
        return slotId == requestedSlotId
            && userId == requestedUserId
            && Objects.equals(waitlistId, requestedWaitlistId);
    }

    public boolean isCompleted() {
        return status == ReservationIdempotencyStatus.COMPLETED;
    }

    public void complete(long createdReservationId) {
        if (isCompleted()) {
            throw new IllegalStateException("Idempotency request is already completed");
        }
        reservationId = createdReservationId;
        status = ReservationIdempotencyStatus.COMPLETED;
        completedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public ReservationResponse toResponse() {
        if (!isCompleted() || reservationId == null) {
            throw new IllegalStateException("Idempotency request is not completed");
        }
        return new ReservationResponse(
            reservationId,
            slotId,
            userId,
            ReservationStatus.RESERVED
        );
    }
}
