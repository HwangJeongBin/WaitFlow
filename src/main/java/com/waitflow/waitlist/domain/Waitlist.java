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

    @Enumerated(EnumType.STRING)
    @Column(name = "waitlist_type", nullable = false, length = 20)
    private WaitlistType type;

    @Column(name = "slot_id")
    private Long slotId;

    @Column(name = "service_name", length = 100)
    private String serviceName;

    @Column(name = "available_from")
    private OffsetDateTime availableFrom;

    @Column(name = "available_until")
    private OffsetDateTime availableUntil;

    @Column(name = "matched_slot_id")
    private Long matchedSlotId;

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
        this.type = WaitlistType.SLOT;
        this.slotId = slotId;
        this.status = WaitlistStatus.WAITING;
    }

    private Waitlist(
        Long userId,
        String serviceName,
        OffsetDateTime availableFrom,
        OffsetDateTime availableUntil
    ) {
        if (userId == null || serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("User id and service name are required");
        }
        if (
            availableFrom == null
                || availableUntil == null
                || !availableFrom.isBefore(availableUntil)
        ) {
            throw new IllegalArgumentException("Availability start must be before end");
        }
        this.userId = userId;
        this.type = WaitlistType.CONDITION;
        this.serviceName = serviceName.trim();
        this.availableFrom = availableFrom;
        this.availableUntil = availableUntil;
        this.status = WaitlistStatus.WAITING;
    }

    public static Waitlist create(Long userId, Long slotId) {
        return new Waitlist(userId, slotId);
    }

    public static Waitlist createCondition(
        Long userId,
        String serviceName,
        OffsetDateTime availableFrom,
        OffsetDateTime availableUntil
    ) {
        return new Waitlist(userId, serviceName, availableFrom, availableUntil);
    }

    @PrePersist
    void setCreatedAt() {
        if (createdAt == null) {
            createdAt = OffsetDateTime.now(ZoneOffset.UTC);
        }
    }

    public void markNotified() {
        if (slotId == null) {
            throw new IllegalStateException("A matched slot is required");
        }
        markNotified(slotId);
    }

    public void markNotified(long matchedSlotId) {
        if (status != WaitlistStatus.WAITING) {
            throw new IllegalStateException("Only a waiting entry can be notified");
        }
        status = WaitlistStatus.NOTIFIED;
        this.matchedSlotId = matchedSlotId;
        notifiedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public void markReserved() {
        if (status != WaitlistStatus.NOTIFIED) {
            throw new IllegalStateException("Only a notified entry can be reserved");
        }
        status = WaitlistStatus.RESERVED;
    }

    public void requeue() {
        if (status != WaitlistStatus.NOTIFIED) {
            throw new IllegalStateException("Only a notified entry can be requeued");
        }
        status = WaitlistStatus.WAITING;
        matchedSlotId = null;
        notifiedAt = null;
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

    public WaitlistType getType() {
        return type;
    }

    public String getServiceName() {
        return serviceName;
    }

    public OffsetDateTime getAvailableFrom() {
        return availableFrom;
    }

    public OffsetDateTime getAvailableUntil() {
        return availableUntil;
    }

    public Long getMatchedSlotId() {
        return matchedSlotId;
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

