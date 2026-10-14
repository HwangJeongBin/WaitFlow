package com.waitflow.notification.service;

import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final WaitlistRepository waitlistRepository;

    public NotificationService(WaitlistRepository waitlistRepository) {
        this.waitlistRepository = waitlistRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void notifyWaitingUsers(long slotId) {
        List<Waitlist> waitingEntries =
            waitlistRepository.findAllBySlotIdAndStatusOrderByCreatedAtAsc(
                slotId,
                WaitlistStatus.WAITING
            );

        for (Waitlist waitlist : waitingEntries) {
            waitlist.markNotified();
            log.info(
                "Vacancy notification simulated: slotId={}, waitlistId={}, userId={}",
                slotId,
                waitlist.getId(),
                waitlist.getUserId()
            );
        }
    }
}
