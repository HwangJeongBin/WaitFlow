package com.waitflow.slot.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@Table(name = "slots")
public class OptimisticSlot {

    @Id
    private Long id;

    @Column(nullable = false)
    private int capacity;

    @Column(name = "reserved_count", nullable = false)
    private int reservedCount;

    @Version
    @Column(nullable = false)
    private long version;

    protected OptimisticSlot() {
    }

    public void reserve() {
        if (!isAvailable()) {
            throw new IllegalStateException("Slot is full");
        }
        reservedCount++;
    }

    public boolean isAvailable() {
        return reservedCount < capacity;
    }

    public Long getId() {
        return id;
    }

    public int getCapacity() {
        return capacity;
    }

    public int getReservedCount() {
        return reservedCount;
    }

    public long getVersion() {
        return version;
    }
}
