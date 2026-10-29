package com.waitflow.reservation.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.domain.OptimisticSlot;
import com.waitflow.slot.repository.OptimisticSlotRepository;
import com.waitflow.user.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OptimisticReservationAttemptService {

    private final OptimisticSlotRepository optimisticSlotRepository;
    private final ReservationRepository reservationRepository;
    private final UserRepository userRepository;

    public OptimisticReservationAttemptService(
        OptimisticSlotRepository optimisticSlotRepository,
        ReservationRepository reservationRepository,
        UserRepository userRepository
    ) {
        this.optimisticSlotRepository = optimisticSlotRepository;
        this.reservationRepository = reservationRepository;
        this.userRepository = userRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ReservationResponse create(long slotId, ReservationCreateRequest request) {
        OptimisticSlot slot = optimisticSlotRepository.findById(slotId)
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
        if (slot.isClosed()) {
            throw new BusinessException(ErrorCode.SLOT_CLOSED);
        }
        if (!slot.isAvailable()) {
            throw new BusinessException(ErrorCode.SLOT_FULL);
        }

        slot.reserve();
        optimisticSlotRepository.flush();

        try {
            Reservation reservation = Reservation.create(userId, slotId);
            return ReservationResponse.from(reservationRepository.saveAndFlush(reservation));
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(ErrorCode.ALREADY_RESERVED);
        }
    }
}
