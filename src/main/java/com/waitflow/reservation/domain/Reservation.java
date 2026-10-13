package com.waitflow.reservation.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Entity
@Table(name = "reservations")
public class Reservation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "slot_id", nullable = false)
    private Long slotId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ReservationStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "canceled_at")
    private OffsetDateTime canceledAt;

    protected Reservation() {
    }

    private Reservation(Long userId, Long slotId) {
        if (userId == null || slotId == null) {
            throw new IllegalArgumentException("User id and slot id are required");
        }
        this.userId = userId;
        this.slotId = slotId;
        this.status = ReservationStatus.RESERVED;
    }

    public static Reservation create(Long userId, Long slotId) {
        return new Reservation(userId, slotId);
    }

    @PrePersist
    void setCreatedAt() {
        if (createdAt == null) {
            createdAt = OffsetDateTime.now(ZoneOffset.UTC);
        }
    }

    public void cancel() {
        if (status == ReservationStatus.CANCELED) {
            throw new IllegalStateException("Reservation is already canceled");
        }
        status = ReservationStatus.CANCELED;
        canceledAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public boolean isCanceled() {
        return status == ReservationStatus.CANCELED;
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public Long getSlotId() {
        return slotId;
    }

    public ReservationStatus getStatus() {
        return status;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getCanceledAt() {
        return canceledAt;
    }
}

