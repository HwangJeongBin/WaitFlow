package com.waitflow.reservation.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.user.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationCreationService {

    private final ReservationRepository reservationRepository;
    private final SlotRepository slotRepository;
    private final UserRepository userRepository;

    public ReservationCreationService(
        ReservationRepository reservationRepository,
        SlotRepository slotRepository,
        UserRepository userRepository
    ) {
        this.reservationRepository = reservationRepository;
        this.slotRepository = slotRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public ReservationResponse create(
        long slotId,
        ReservationCreateRequest request,
        boolean pessimisticLockEnabled
    ) {
        Slot slot = getSlot(slotId, pessimisticLockEnabled);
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
        Reservation reservation = Reservation.create(userId, slotId);

        try {
            return ReservationResponse.from(reservationRepository.saveAndFlush(reservation));
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(ErrorCode.ALREADY_RESERVED);
        }
    }

    private Slot getSlot(long slotId, boolean pessimisticLockEnabled) {
        if (pessimisticLockEnabled) {
            return slotRepository.findByIdForUpdate(slotId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
        }
        return slotRepository.findById(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
    }
}
