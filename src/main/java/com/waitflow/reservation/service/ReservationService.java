package com.waitflow.reservation.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.event.ReservationCanceledEvent;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.user.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {

    private final ReservationRepository reservationRepository;
    private final SlotRepository slotRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final boolean pessimisticLockEnabled;

    public ReservationService(
        ReservationRepository reservationRepository,
        SlotRepository slotRepository,
        UserRepository userRepository,
        ApplicationEventPublisher eventPublisher,
        @Value("${waitflow.reservation.pessimistic-lock-enabled:false}")
        boolean pessimisticLockEnabled
    ) {
        this.reservationRepository = reservationRepository;
        this.slotRepository = slotRepository;
        this.userRepository = userRepository;
        this.eventPublisher = eventPublisher;
        this.pessimisticLockEnabled = pessimisticLockEnabled;
    }

    @Transactional
    public ReservationResponse create(long slotId, ReservationCreateRequest request) {
        Slot slot = getSlotForReservation(slotId);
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

    @Transactional
    public void cancel(long reservationId) {
        Reservation reservation = reservationRepository.findById(reservationId)
            .orElseThrow(() -> new BusinessException(ErrorCode.RESERVATION_NOT_FOUND));

        if (reservation.isCanceled()) {
            throw new BusinessException(ErrorCode.ALREADY_CANCELED);
        }

        Slot slot = getSlot(reservation.getSlotId());
        reservation.cancel();
        slot.cancelReservation();
        eventPublisher.publishEvent(new ReservationCanceledEvent(slot.getId()));
    }

    private Slot getSlot(long slotId) {
        return slotRepository.findById(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
    }

    private Slot getSlotForReservation(long slotId) {
        if (pessimisticLockEnabled) {
            return slotRepository.findByIdForUpdate(slotId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
        }
        return getSlot(slotId);
    }
}

