package com.waitflow.reservation.repository;

import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {

    List<Reservation> findAllByUserIdOrderByCreatedAtDesc(Long userId);

    List<Reservation> findFirst100ByOrderByCreatedAtDesc();

    boolean existsByUserIdAndSlotIdAndStatus(
        Long userId,
        Long slotId,
        ReservationStatus status
    );

    long countBySlotIdAndStatus(Long slotId, ReservationStatus status);

    Optional<Reservation> findByHoldId(String holdId);
}

