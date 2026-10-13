package com.waitflow.waitlist.domain;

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
@Table(name = "waitlists")
public class Waitlist {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "slot_id", nullable = false)
    private Long slotId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private WaitlistStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "notified_at")
    private OffsetDateTime notifiedAt;

    protected Waitlist() {
    }

    private Waitlist(Long userId, Long slotId) {
        if (userId == null || slotId == null) {
            throw new IllegalArgumentException("User id and slot id are required");
        }
        this.userId = userId;
        this.slotId = slotId;
        this.status = WaitlistStatus.WAITING;
    }

    public static Waitlist create(Long userId, Long slotId) {
        return new Waitlist(userId, slotId);
    }

    @PrePersist
    void setCreatedAt() {
        if (createdAt == null) {
            createdAt = OffsetDateTime.now(ZoneOffset.UTC);
        }
    }

    public void markNotified() {
        if (status != WaitlistStatus.WAITING) {
            throw new IllegalStateException("Only a waiting entry can be notified");
        }
        status = WaitlistStatus.NOTIFIED;
        notifiedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public void markReserved() {
        if (status != WaitlistStatus.NOTIFIED) {
            throw new IllegalStateException("Only a notified entry can be reserved");
        }
        status = WaitlistStatus.RESERVED;
    }

    public void cancel() {
        if (status != WaitlistStatus.WAITING && status != WaitlistStatus.NOTIFIED) {
            throw new IllegalStateException("Only an active waitlist entry can be canceled");
        }
        status = WaitlistStatus.CANCELED;
    }

    public boolean isCanceled() {
        return status == WaitlistStatus.CANCELED;
    }

    public boolean isReserved() {
        return status == WaitlistStatus.RESERVED;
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

    public WaitlistStatus getStatus() {
        return status;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getNotifiedAt() {
        return notifiedAt;
    }
}

