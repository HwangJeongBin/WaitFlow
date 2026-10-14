package com.waitflow.notification.service;

import com.waitflow.common.metrics.WaitflowMetrics;
import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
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
    private final WaitflowMetrics metrics;
    private final SlotRepository slotRepository;

    public NotificationService(
        WaitlistRepository waitlistRepository,
        WaitflowMetrics metrics,
        SlotRepository slotRepository
    ) {
        this.waitlistRepository = waitlistRepository;
        this.metrics = metrics;
        this.slotRepository = slotRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void notifyWaitingUsers(long slotId) {
        Slot slot = slotRepository.findById(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
        List<Waitlist> waitingEntries = waitlistRepository.findNotificationCandidates(
            slotId,
            slot.getServiceName(),
            slot.getStartAt(),
            slot.getEndAt(),
            WaitlistStatus.WAITING
        );

        for (Waitlist waitlist : waitingEntries) {
            waitlist.markNotified(slotId);
            log.info(
                "Vacancy notification simulated: slotId={}, waitlistId={}, userId={}",
                slotId,
                waitlist.getId(),
                waitlist.getUserId()
            );
        }
        metrics.recordNotifiedUsers(waitingEntries.size());
    }
}
