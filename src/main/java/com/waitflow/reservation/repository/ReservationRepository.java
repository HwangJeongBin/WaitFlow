package com.waitflow.reservation.repository;

import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.time.OffsetDateTime;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

    @Query("""
        select count(reservation)
        from Reservation reservation, Slot slot
        where reservation.slotId = slot.id
          and reservation.status = com.waitflow.reservation.domain.ReservationStatus.RESERVED
          and slot.endAt > :now
        """)
    long countUpcomingActive(@Param("now") OffsetDateTime now);
}

