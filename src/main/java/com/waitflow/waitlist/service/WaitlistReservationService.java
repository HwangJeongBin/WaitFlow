package com.waitflow.waitlist.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.repository.WaitlistRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WaitlistReservationService {

    private final WaitlistRepository waitlistRepository;
    private final SlotRepository slotRepository;

    public WaitlistReservationService(
        WaitlistRepository waitlistRepository,
        SlotRepository slotRepository
    ) {
        this.waitlistRepository = waitlistRepository;
        this.slotRepository = slotRepository;
    }

    @Transactional
    public void validateClaim(long slotId, long userId, Long waitlistId) {
        if (waitlistId == null) {
            return;
        }
        Waitlist waitlist = waitlistRepository.findById(waitlistId)
            .orElseThrow(() -> new BusinessException(ErrorCode.WAITLIST_NOT_FOUND));
        if (waitlist.getStatus() != WaitlistStatus.NOTIFIED) {
            throw new BusinessException(ErrorCode.WAITLIST_NOT_NOTIFIED);
        }
        validateMatch(waitlist, slotId, userId);
    }

    @Transactional
    public void completeReservation(long slotId, long userId, Long waitlistId) {
        Waitlist winningWaitlist = null;
        if (waitlistId != null) {
            winningWaitlist = getForUpdate(waitlistId);
            if (winningWaitlist.getStatus() != WaitlistStatus.NOTIFIED) {
                throw new BusinessException(ErrorCode.WAITLIST_NOT_NOTIFIED);
            }
            validateMatch(winningWaitlist, slotId, userId);
            winningWaitlist.markReserved();
        }

        Slot slot = slotRepository.findById(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
        if (slot.isAvailable()) {
            return;
        }

        Long winningWaitlistId = winningWaitlist == null
            ? null
            : winningWaitlist.getId();
        waitlistRepository
            .findAllByMatchedSlotIdAndStatusOrderByCreatedAtAsc(
                slotId,
                WaitlistStatus.NOTIFIED
            )
            .stream()
            .filter(waitlist -> !waitlist.getId().equals(winningWaitlistId))
            .forEach(Waitlist::requeue);
    }

    private Waitlist getForUpdate(long waitlistId) {
        return waitlistRepository.findByIdForUpdate(waitlistId)
            .orElseThrow(() -> new BusinessException(ErrorCode.WAITLIST_NOT_FOUND));
    }

    private void validateMatch(Waitlist waitlist, long slotId, long userId) {
        if (!waitlist.getUserId().equals(userId)
            || !Long.valueOf(slotId).equals(waitlist.getMatchedSlotId())) {
            throw new BusinessException(ErrorCode.WAITLIST_RESERVATION_MISMATCH);
        }
    }
}
