package com.waitflow.reservation.repository;

import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {

    boolean existsByUserIdAndSlotIdAndStatus(
        Long userId,
        Long slotId,
        ReservationStatus status
    );

    long countBySlotIdAndStatus(Long slotId, ReservationStatus status);
}

