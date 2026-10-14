package com.waitflow.waitlist.repository;

import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WaitlistRepository extends JpaRepository<Waitlist, Long> {

    boolean existsByUserIdAndSlotIdAndStatusIn(
        Long userId,
        Long slotId,
        Collection<WaitlistStatus> statuses
    );

    List<Waitlist> findAllByUserIdOrderByCreatedAtDesc(Long userId);

    List<Waitlist> findAllBySlotIdAndStatusOrderByCreatedAtAsc(
        Long slotId,
        WaitlistStatus status
    );
}

