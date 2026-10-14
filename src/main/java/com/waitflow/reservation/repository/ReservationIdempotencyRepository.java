package com.waitflow.reservation.repository;

import com.waitflow.reservation.domain.ReservationIdempotency;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReservationIdempotencyRepository
    extends JpaRepository<ReservationIdempotency, String> {

    @Modifying
    @Query(value = """
        INSERT INTO reservation_idempotency_keys (
            idempotency_key,
            slot_id,
            user_id,
            waitlist_id,
            status
        ) VALUES (
            :idempotencyKey,
            :slotId,
            :userId,
            :waitlistId,
            'PROCESSING'
        )
        ON CONFLICT (idempotency_key) DO NOTHING
        """, nativeQuery = true)
    int insertIfAbsent(
        @Param("idempotencyKey") String idempotencyKey,
        @Param("slotId") long slotId,
        @Param("userId") long userId,
        @Param("waitlistId") Long waitlistId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        SELECT request
        FROM ReservationIdempotency request
        WHERE request.idempotencyKey = :idempotencyKey
        """)
    Optional<ReservationIdempotency> findByIdForUpdate(
        @Param("idempotencyKey") String idempotencyKey
    );
}
