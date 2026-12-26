package com.waitflow.reservation.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.common.security.DemoUserContext;
import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.event.ReservationCanceledEvent;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.waitlist.service.WaitlistReservationService;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationRescheduleService {

    private final ReservationRepository reservationRepository;
    private final SlotRepository slotRepository;
    private final WaitlistReservationService waitlistReservationService;
    private final ApplicationEventPublisher eventPublisher;

    public ReservationRescheduleService(
        ReservationRepository reservationRepository,
        SlotRepository slotRepository,
        WaitlistReservationService waitlistReservationService,
        ApplicationEventPublisher eventPublisher
    ) {
        this.reservationRepository = reservationRepository;
        this.slotRepository = slotRepository;
        this.waitlistReservationService = waitlistReservationService;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public ReservationResponse reschedule(
        long reservationId,
        long targetSlotId,
        long actorUserId
    ) {
        Reservation reservation = reservationRepository.findByIdForUpdate(reservationId)
            .orElseThrow(() -> new BusinessException(ErrorCode.RESERVATION_NOT_FOUND));
        DemoUserContext.verifyOwnership(actorUserId, reservation.getUserId());
        if (reservation.isCanceled()) {
            throw new BusinessException(ErrorCode.ALREADY_CANCELED);
        }

        long sourceSlotId = reservation.getSlotId();
        if (sourceSlotId == targetSlotId) {
            throw new BusinessException(ErrorCode.RESERVATION_SAME_SLOT);
        }

        List<Slot> lockedSlots = lockSlotsInOrder(sourceSlotId, targetSlotId);
        Slot sourceSlot = findLockedSlot(lockedSlots, sourceSlotId);
        Slot targetSlot = findLockedSlot(lockedSlots, targetSlotId);

        if (reservationRepository.existsByUserIdAndSlotIdAndStatus(
            reservation.getUserId(),
            targetSlotId,
            ReservationStatus.RESERVED
        )) {
            throw new BusinessException(ErrorCode.ALREADY_RESERVED);
        }
        if (targetSlot.isClosed()) {
            throw new BusinessException(ErrorCode.SLOT_CLOSED);
        }
        if (!targetSlot.isAvailable()) {
            throw new BusinessException(ErrorCode.SLOT_FULL);
        }

        targetSlot.reserve();
        sourceSlot.cancelReservation();
        reservation.reschedule(targetSlotId);

        try {
            reservationRepository.flush();
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(ErrorCode.ALREADY_RESERVED);
        }

        waitlistReservationService.completeReservation(
            targetSlotId,
            reservation.getUserId(),
            null
        );
        eventPublisher.publishEvent(ReservationCanceledEvent.create(sourceSlotId));
        return ReservationResponse.from(reservation);
    }

    private List<Slot> lockSlotsInOrder(long sourceSlotId, long targetSlotId) {
        long firstId = Math.min(sourceSlotId, targetSlotId);
        long secondId = Math.max(sourceSlotId, targetSlotId);
        Slot first = slotRepository.findByIdForUpdate(firstId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
        Slot second = slotRepository.findByIdForUpdate(secondId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
        return List.of(first, second);
    }

    private Slot findLockedSlot(List<Slot> slots, long slotId) {
        return slots.stream()
            .filter(slot -> slot.getId() == slotId)
            .findFirst()
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
    }
}
