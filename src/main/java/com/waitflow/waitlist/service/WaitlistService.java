package com.waitflow.waitlist.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.common.security.DemoUserContext;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.user.repository.UserRepository;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.domain.WaitlistStatus;
import com.waitflow.waitlist.dto.WaitlistCreateRequest;
import com.waitflow.waitlist.dto.ConditionalWaitlistCreateRequest;
import com.waitflow.waitlist.dto.WaitlistResponse;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WaitlistService {

    private static final List<WaitlistStatus> ACTIVE_STATUSES = List.of(
        WaitlistStatus.WAITING,
        WaitlistStatus.NOTIFIED
    );

    private final WaitlistRepository waitlistRepository;
    private final SlotRepository slotRepository;
    private final UserRepository userRepository;
    private final ReservationRepository reservationRepository;

    public WaitlistService(
        WaitlistRepository waitlistRepository,
        SlotRepository slotRepository,
        UserRepository userRepository,
        ReservationRepository reservationRepository
    ) {
        this.waitlistRepository = waitlistRepository;
        this.slotRepository = slotRepository;
        this.userRepository = userRepository;
        this.reservationRepository = reservationRepository;
    }

    @Transactional
    public WaitlistResponse register(long slotId, WaitlistCreateRequest request) {
        Slot slot = slotRepository.findById(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
        Long userId = request.userId();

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
        if (waitlistRepository.existsByUserIdAndSlotIdAndStatusIn(
            userId,
            slotId,
            ACTIVE_STATUSES
        )) {
            throw new BusinessException(ErrorCode.ALREADY_WAITING);
        }
        if (slot.isClosed()) {
            throw new BusinessException(ErrorCode.SLOT_CLOSED);
        }
        if (slot.isAvailable()) {
            throw new BusinessException(ErrorCode.SLOT_AVAILABLE);
        }

        try {
            Waitlist waitlist = waitlistRepository.saveAndFlush(Waitlist.create(userId, slotId));
            return WaitlistResponse.from(waitlist);
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(ErrorCode.ALREADY_WAITING);
        }
    }

    @Transactional
    public WaitlistResponse registerCondition(ConditionalWaitlistCreateRequest request) {
        Long userId = request.userId();
        if (!userRepository.existsById(userId)) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        if (slotRepository.existsAvailableMatchingCondition(
            request.serviceName(),
            request.availableFrom(),
            request.availableUntil()
        )) {
            throw new BusinessException(ErrorCode.SLOT_AVAILABLE);
        }
        if (
            waitlistRepository
                .existsByUserIdAndServiceNameIgnoreCaseAndAvailableFromAndAvailableUntilAndStatusIn(
                    userId,
                    request.serviceName().trim(),
                    request.availableFrom(),
                    request.availableUntil(),
                    ACTIVE_STATUSES
                )
        ) {
            throw new BusinessException(ErrorCode.ALREADY_WAITING);
        }

        try {
            Waitlist waitlist = waitlistRepository.saveAndFlush(
                Waitlist.createCondition(
                    userId,
                    request.serviceName(),
                    request.availableFrom(),
                    request.availableUntil()
                )
            );
            return WaitlistResponse.from(waitlist);
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(ErrorCode.ALREADY_WAITING);
        }
    }

    @Transactional
    public void cancel(long waitlistId) {
        cancel(waitlistId, null);
    }

    @Transactional
    public void cancelOwnedBy(long waitlistId, long actorUserId) {
        cancel(waitlistId, actorUserId);
    }

    private void cancel(long waitlistId, Long actorUserId) {
        Waitlist waitlist = waitlistRepository.findByIdForUpdate(waitlistId)
            .orElseThrow(() -> new BusinessException(ErrorCode.WAITLIST_NOT_FOUND));
        if (actorUserId != null) {
            DemoUserContext.verifyOwnership(actorUserId, waitlist.getUserId());
        }

        if (waitlist.isCanceled()) {
            return;
        }
        if (waitlist.isReserved()) {
            throw new BusinessException(ErrorCode.ALREADY_RESERVED);
        }
        waitlist.cancel();
    }

    @Transactional(readOnly = true)
    public List<WaitlistResponse> getUserWaitlists(long userId) {
        if (!userRepository.existsById(userId)) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        return waitlistRepository.findAllByUserIdOrderByCreatedAtDesc(userId)
            .stream()
            .map(WaitlistResponse::from)
            .toList();
    }
}

