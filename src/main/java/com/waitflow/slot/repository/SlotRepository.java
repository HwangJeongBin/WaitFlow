package com.waitflow.slot.repository;

import com.waitflow.slot.domain.Slot;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.time.OffsetDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SlotRepository extends JpaRepository<Slot, Long> {

    List<Slot> findAllByOrderByStartAtAsc();

    boolean existsByServiceNameIgnoreCaseAndStartAt(
        String serviceName,
        OffsetDateTime startAt
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select slot from Slot slot where slot.id = :slotId")
    Optional<Slot> findByIdForUpdate(@Param("slotId") Long slotId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE slots
        SET reserved_count = reserved_count + 1,
            version = version + 1
        WHERE id = :slotId
          AND status = 'OPEN'
          AND reserved_count < capacity
        """, nativeQuery = true)
    int incrementReservedCountIfAvailable(@Param("slotId") Long slotId);

    @Query("""
        select (count(slot) > 0)
        from Slot slot
        where lower(slot.serviceName) = lower(:serviceName)
          and slot.status = com.waitflow.slot.domain.SlotStatus.OPEN
          and slot.startAt >= :availableFrom
          and slot.endAt <= :availableUntil
          and slot.reservedCount < slot.capacity
        """)
    boolean existsAvailableMatchingCondition(
        @Param("serviceName") String serviceName,
        @Param("availableFrom") OffsetDateTime availableFrom,
        @Param("availableUntil") OffsetDateTime availableUntil
    );

    @Query("""
        select count(slot) as upcomingSlots,
          coalesce(sum(case
            when slot.status = com.waitflow.slot.domain.SlotStatus.OPEN then 1
            else 0
          end), 0) as openSlots,
          coalesce(sum(case
            when slot.status = com.waitflow.slot.domain.SlotStatus.OPEN then slot.capacity
            else 0
          end), 0) as totalCapacity,
          coalesce(sum(case
            when slot.status = com.waitflow.slot.domain.SlotStatus.OPEN then slot.reservedCount
            else 0
          end), 0) as reservedSeats
        from Slot slot
        where slot.endAt > :now
        """)
    SlotAnalyticsProjection summarizeUpcoming(@Param("now") OffsetDateTime now);
}

