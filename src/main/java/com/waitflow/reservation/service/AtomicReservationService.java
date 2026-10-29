package com.waitflow.reservation.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.user.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AtomicReservationService {

    private final ReservationRepository reservationRepository;
    private final SlotRepository slotRepository;
    private final UserRepository userRepository;

    public AtomicReservationService(
        ReservationRepository reservationRepository,
        SlotRepository slotRepository,
        UserRepository userRepository
    ) {
        this.reservationRepository = reservationRepository;
        this.slotRepository = slotRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public ReservationResponse create(long slotId, ReservationCreateRequest request) {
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

        int updatedRows = slotRepository.incrementReservedCountIfAvailable(slotId);
        if (updatedRows == 0) {
            var slot = slotRepository.findById(slotId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
            if (slot.isClosed()) {
                throw new BusinessException(ErrorCode.SLOT_CLOSED);
            }
            throw new BusinessException(ErrorCode.SLOT_FULL);
        }

        try {
            Reservation reservation = Reservation.create(userId, slotId);
            return ReservationResponse.from(reservationRepository.saveAndFlush(reservation));
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(ErrorCode.ALREADY_RESERVED);
        }
    }
}
