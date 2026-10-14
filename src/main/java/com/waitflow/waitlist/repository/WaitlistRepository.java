package com.waitflow.waitlist.repository;

import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.OffsetDateTime;

public interface WaitlistRepository extends JpaRepository<Waitlist, Long> {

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

    List<Waitlist> findAllBySlotIdAndStatusOrderByCreatedAtAsc(
        Long slotId,
        WaitlistStatus status
    );

    @Query("""
        select waitlist
        from Waitlist waitlist
        where waitlist.status = :status
          and (
            waitlist.slotId = :slotId
            or (
              waitlist.type = com.waitflow.waitlist.domain.WaitlistType.CONDITION
              and lower(waitlist.serviceName) = lower(:serviceName)
              and waitlist.availableFrom <= :slotStart
              and waitlist.availableUntil >= :slotEnd
            )
          )
        order by waitlist.createdAt asc
        """)
    List<Waitlist> findNotificationCandidates(
        @Param("slotId") Long slotId,
        @Param("serviceName") String serviceName,
        @Param("slotStart") OffsetDateTime slotStart,
        @Param("slotEnd") OffsetDateTime slotEnd,
        @Param("status") WaitlistStatus status
    );
}

