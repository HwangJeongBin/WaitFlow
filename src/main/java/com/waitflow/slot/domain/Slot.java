package com.waitflow.slot.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Entity
@Table(name = "slots")
public class Slot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "service_name", nullable = false, length = 100)
    private String serviceName;

    @Column(name = "start_at", nullable = false)
    private OffsetDateTime startAt;

    @Column(name = "end_at", nullable = false)
    private OffsetDateTime endAt;

    @Column(nullable = false)
    private int capacity;

    @Column(name = "reserved_count", nullable = false)
    private int reservedCount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SlotStatus status;

    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    protected Slot() {
    }

    private Slot(String serviceName, OffsetDateTime startAt, OffsetDateTime endAt, int capacity) {
        validate(serviceName, startAt, endAt, capacity);
        this.serviceName = serviceName;
        this.startAt = startAt;
        this.endAt = endAt;
        this.capacity = capacity;
        this.reservedCount = 0;
        this.status = SlotStatus.OPEN;
        this.version = 0;
    }

    public static Slot create(
        String serviceName,
        OffsetDateTime startAt,
        OffsetDateTime endAt,
        int capacity
    ) {
        return new Slot(serviceName, startAt, endAt, capacity);
    }

    @PrePersist
    void setCreatedAt() {
        if (createdAt == null) {
            createdAt = OffsetDateTime.now(ZoneOffset.UTC);
        }
    }

    public void reserve() {
        if (!isAvailable()) {
            throw new IllegalStateException("Slot is full");
        }
        reservedCount++;
    }

    public void cancelReservation() {
        if (reservedCount == 0) {
            throw new IllegalStateException("Slot has no reservation to cancel");
        }
        reservedCount--;
    }

    public boolean isAvailable() {
        return status == SlotStatus.OPEN && reservedCount < capacity;
    }

    public void updateCapacity(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Slot capacity must be positive");
        }
        if (capacity < reservedCount) {
            throw new IllegalStateException("Slot capacity cannot be below reserved count");
        }
        this.capacity = capacity;
    }

    public void changeStatus(SlotStatus status) {
        if (status == null) {
            throw new IllegalArgumentException("Slot status must not be null");
        }
        this.status = status;
    }

    public boolean isClosed() {
        return status == SlotStatus.CLOSED;
    }

    public int getRemainingCapacity() {
        return capacity - reservedCount;
    }

    private static void validate(
        String serviceName,
        OffsetDateTime startAt,
        OffsetDateTime endAt,
        int capacity
    ) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("Service name must not be blank");
        }
        if (startAt == null || endAt == null || !startAt.isBefore(endAt)) {
            throw new IllegalArgumentException("Slot start time must be before end time");
        }
        if (capacity <= 0) {
            throw new IllegalArgumentException("Slot capacity must be positive");
        }
    }

    public Long getId() {
        return id;
    }

    public String getServiceName() {
        return serviceName;
    }

    public OffsetDateTime getStartAt() {
        return startAt;
    }

    public OffsetDateTime getEndAt() {
        return endAt;
    }

    public int getCapacity() {
        return capacity;
    }

    public int getReservedCount() {
        return reservedCount;
    }

    public SlotStatus getStatus() {
        return status;
    }

    public long getVersion() {
        return version;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}

