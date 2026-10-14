package com.waitflow.slot.repository;

import com.waitflow.slot.domain.Slot;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SlotRepository extends JpaRepository<Slot, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select slot from Slot slot where slot.id = :slotId")
    Optional<Slot> findByIdForUpdate(@Param("slotId") Long slotId);
}

