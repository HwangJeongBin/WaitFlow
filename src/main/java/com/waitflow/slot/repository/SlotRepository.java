package com.waitflow.slot.repository;

import com.waitflow.slot.domain.Slot;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SlotRepository extends JpaRepository<Slot, Long> {
}

