package com.waitflow.waitlist.repository;

import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import jakarta.persistence.LockModeType;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WaitlistRepository extends JpaRepository<Waitlist, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select waitlist from Waitlist waitlist where waitlist.id = :waitlistId")
    Optional<Waitlist> findByIdForUpdate(@Param("waitlistId") Long waitlistId);

    boolean existsByUserIdAndSlotIdAndStatusIn(
        Long userId,
        Long slotId,
        Collection<WaitlistStatus> statuses
    );

    boolean existsByUserIdAndServiceNameIgnoreCaseAndAvailableFromAndAvailableUntilAndStatusIn(
        Long userId,
        String serviceName,
        OffsetDateTime availableFrom,
        OffsetDateTime availableUntil,
        Collection<WaitlistStatus> statuses
    );

    List<Waitlist> findAllByUserIdOrderByCreatedAtDesc(Long userId);

    List<Waitlist> findFirst100ByOrderByCreatedAtDesc();

    @Query("""
        select coalesce(sum(case
            when waitlist.status in (
              com.waitflow.waitlist.domain.WaitlistStatus.WAITING,
              com.waitflow.waitlist.domain.WaitlistStatus.NOTIFIED
            ) then 1 else 0
          end), 0) as activeWaitlists,
          coalesce(sum(case
            when waitlist.status = com.waitflow.waitlist.domain.WaitlistStatus.NOTIFIED
            then 1 else 0
          end), 0) as notifiedWaitlists,
          coalesce(sum(case
            when waitlist.status = com.waitflow.waitlist.domain.WaitlistStatus.RESERVED
            then 1 else 0
          end), 0) as convertedWaitlists,
          coalesce(sum(case
            when waitlist.status = com.waitflow.waitlist.domain.WaitlistStatus.CANCELED
            then 1 else 0
          end), 0) as canceledWaitlists
        from Waitlist waitlist
        """)
    WaitlistAnalyticsProjection summarizeStatuses();

    List<Waitlist> findAllBySlotIdAndStatusOrderByCreatedAtAsc(
        Long slotId,
        WaitlistStatus status
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<Waitlist> findAllByMatchedSlotIdAndStatusOrderByCreatedAtAsc(
        Long matchedSlotId,
        WaitlistStatus status
    );

    @Query("""
        select waitlist
        from Waitlist waitlist
        where waitlist.slotId = :slotId
          and waitlist.status = :status
        order by waitlist.createdAt asc
        """)
    List<Waitlist> findSlotNotificationCandidates(
        @Param("slotId") Long slotId,
        @Param("status") WaitlistStatus status,
        Pageable pageable
    );

    @Query("""
        select waitlist
        from Waitlist waitlist
        where waitlist.type = com.waitflow.waitlist.domain.WaitlistType.CONDITION
          and waitlist.status = :status
          and lower(waitlist.serviceName) = lower(:serviceName)
          and waitlist.availableFrom <= :slotStart
          and waitlist.availableUntil >= :slotEnd
        order by waitlist.createdAt asc
        """)
    List<Waitlist> findConditionNotificationCandidates(
        @Param("serviceName") String serviceName,
        @Param("slotStart") OffsetDateTime slotStart,
        @Param("slotEnd") OffsetDateTime slotEnd,
        @Param("status") WaitlistStatus status,
        Pageable pageable
    );
}

