package com.waitflow.reservation.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.common.security.DemoUserContext;
import com.waitflow.reservation.domain.ReservationHold;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationHoldResponse;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.slot.service.SlotCache;
import com.waitflow.user.repository.UserRepository;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationHoldService {

    private static final Logger log = LoggerFactory.getLogger(ReservationHoldService.class);

    private final ReservationHoldStore holdStore;
    private final ReservationHoldConfirmationService confirmationService;
    private final ReservationRepository reservationRepository;
    private final SlotRepository slotRepository;
    private final UserRepository userRepository;
    private final SlotCache slotCache;

    public ReservationHoldService(
        ReservationHoldStore holdStore,
        ReservationHoldConfirmationService confirmationService,
        ReservationRepository reservationRepository,
        SlotRepository slotRepository,
        UserRepository userRepository,
        SlotCache slotCache
    ) {
        this.holdStore = holdStore;
        this.confirmationService = confirmationService;
        this.reservationRepository = reservationRepository;
        this.slotRepository = slotRepository;
        this.userRepository = userRepository;
        this.slotCache = slotCache;
    }

    @Transactional(readOnly = true)
    public ReservationHoldResponse create(
        long slotId,
        long userId
    ) {
        if (!userRepository.existsById(userId)) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        if (reservationRepository.existsByUserIdAndSlotIdAndStatus(
            userId,
            slotId,
            ReservationStatus.RESERVED
        )) {
            throw new BusinessException(ErrorCode.ALREADY_RESERVED);
        }

        Slot slot = slotRepository.findById(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
        if (slot.isClosed()) {
            throw new BusinessException(ErrorCode.SLOT_CLOSED);
        }
        int remainingCapacity = slot.getRemainingCapacity();
        if (remainingCapacity == 0) {
            throw new BusinessException(ErrorCode.SLOT_FULL);
        }

        return ReservationHoldResponse.from(
            holdStore.acquire(slotId, userId, remainingCapacity)
        );
    }

    public ReservationResponse confirm(String holdId, long actorUserId) {
        return findConfirmed(holdId, actorUserId)
            .or(() -> holdStore.get(holdId)
                .map(hold -> confirmActiveHold(hold, actorUserId)))
            // 두 조회 사이에 다른 요청이 확정을 커밋하고 Hold를 해제했을 수 있다.
            .or(() -> findConfirmed(holdId, actorUserId))
            .orElseThrow(() -> new BusinessException(ErrorCode.HOLD_NOT_FOUND_OR_EXPIRED));
    }

    @Transactional(readOnly = true)
    public Optional<ReservationHoldResponse> findActiveByUserId(long userId) {
        if (!userRepository.existsById(userId)) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        return holdStore.findByUserId(userId)
            .map(ReservationHoldResponse::from);
    }

    public void cancel(String holdId, long actorUserId) {
        ReservationHold hold = getActiveHold(holdId);
        DemoUserContext.verifyOwnership(actorUserId, hold.userId());
        holdStore.release(hold);
    }

    private Optional<ReservationResponse> findConfirmed(String holdId, long actorUserId) {
        return reservationRepository.findByHoldId(holdId)
            .map(reservation -> {
                DemoUserContext.verifyOwnership(actorUserId, reservation.getUserId());
                return ReservationResponse.from(reservation);
            });
    }

    private ReservationResponse confirmActiveHold(ReservationHold hold, long actorUserId) {
        DemoUserContext.verifyOwnership(actorUserId, hold.userId());
        ReservationResponse response = confirmationService.confirm(hold);
        try {
            holdStore.release(hold);
        } catch (BusinessException exception) {
            log.warn("Confirmed reservation but could not release hold: holdId={}", hold.holdId());
        }
        slotCache.evict(hold.slotId());
        return response;
    }

    private ReservationHold getActiveHold(String holdId) {
        return holdStore.get(holdId)
            .orElseThrow(() -> new BusinessException(ErrorCode.HOLD_NOT_FOUND_OR_EXPIRED));
    }
}
