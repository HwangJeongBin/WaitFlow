package com.waitflow.notification.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.common.metrics.WaitflowMetrics;
import com.waitflow.notification.delivery.NotificationDeliveryCreationService;
import com.waitflow.notification.inbox.NotificationInbox;
import com.waitflow.notification.inbox.NotificationInboxRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private static final int MAX_NOTIFICATIONS_PER_VACANCY = 100;
    private static final PageRequest CANDIDATE_LIMIT = PageRequest.of(
        0,
        MAX_NOTIFICATIONS_PER_VACANCY
    );
    private static final Comparator<Waitlist> OLDEST_FIRST = Comparator
        .comparing(Waitlist::getCreatedAt)
        .thenComparing(Waitlist::getId);

    private final WaitlistRepository waitlistRepository;
    private final WaitflowMetrics metrics;
    private final SlotRepository slotRepository;
    private final NotificationInboxRepository inboxRepository;
    private final NotificationSlotLock slotLock;
    private final NotificationDeliveryCreationService deliveryCreationService;

    public NotificationService(
        WaitlistRepository waitlistRepository,
        WaitflowMetrics metrics,
        SlotRepository slotRepository,
        NotificationInboxRepository inboxRepository,
        NotificationSlotLock slotLock,
        NotificationDeliveryCreationService deliveryCreationService
    ) {
        this.waitlistRepository = waitlistRepository;
        this.metrics = metrics;
        this.slotRepository = slotRepository;
        this.inboxRepository = inboxRepository;
        this.slotLock = slotLock;
        this.deliveryCreationService = deliveryCreationService;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void notifyWaitingUsers(UUID eventId, long slotId, OffsetDateTime occurredAt) {
        if (!claimEvent(eventId, slotId)) {
            return;
        }
        slotLock.lock(slotId);

        Slot slot = slotRepository.findById(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
        List<Waitlist> slotCandidates = waitlistRepository.findSlotNotificationCandidates(
            slotId,
            WaitlistStatus.WAITING,
            CANDIDATE_LIMIT
        );
        List<Waitlist> conditionCandidates =
            waitlistRepository.findConditionNotificationCandidates(
                slot.getServiceName(),
                slot.getStartAt(),
                slot.getEndAt(),
                WaitlistStatus.WAITING,
                CANDIDATE_LIMIT
            );
        List<Waitlist> waitingEntries = Stream
            .concat(slotCandidates.stream(), conditionCandidates.stream())
            .sorted(OLDEST_FIRST)
            .limit(MAX_NOTIFICATIONS_PER_VACANCY)
            .toList();

        for (Waitlist waitlist : waitingEntries) {
            waitlist.markNotified(slotId);
            log.info(
                "Vacancy notification simulated: slotId={}, waitlistId={}, userId={}",
                slotId,
                waitlist.getId(),
                waitlist.getUserId()
            );
        }
        deliveryCreationService.createPending(eventId, slotId, occurredAt, waitingEntries);
        metrics.recordNotifiedUsers(waitingEntries.size());
    }

    private boolean claimEvent(UUID eventId, long slotId) {
        if (inboxRepository.insertIfAbsent(eventId, slotId) == 1) {
            return true;
        }
        NotificationInbox existing = inboxRepository.findById(eventId)
            .orElseThrow(() -> new IllegalStateException(
                "Notification inbox event was not created"
            ));
        if (!existing.getSlotId().equals(slotId)) {
            throw new IllegalStateException(
                "Vacancy event was reused for a different slot: " + eventId
            );
        }
        return false;
    }
}
