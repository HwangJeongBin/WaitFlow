package com.waitflow.slot.repository;

import com.waitflow.slot.domain.Slot;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SlotRepository extends JpaRepository<Slot, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select slot from Slot slot where slot.id = :slotId")
    Optional<Slot> findByIdForUpdate(@Param("slotId") Long slotId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE slots
        SET reserved_count = reserved_count + 1,
            version = version + 1
        WHERE id = :slotId
          AND reserved_count < capacity
        """, nativeQuery = true)
    int incrementReservedCountIfAvailable(@Param("slotId") Long slotId);
}

