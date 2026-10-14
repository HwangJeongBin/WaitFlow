package com.waitflow.slot.repository;

import com.waitflow.slot.domain.OptimisticSlot;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OptimisticSlotRepository extends JpaRepository<OptimisticSlot, Long> {
}
