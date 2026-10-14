package com.waitflow.reservation.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.common.metrics.WaitflowMetrics;
import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.event.ReservationCanceledEvent;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.slot.service.SlotCache;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {

    private final ReservationRepository reservationRepository;
    private final SlotRepository slotRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final ReservationCreationService reservationCreationService;
    private final OptimisticReservationService optimisticReservationService;
    private final AtomicReservationService atomicReservationService;
    private final ReservationIdempotencyService reservationIdempotencyService;
    private final SlotCache slotCache;
    private final WaitflowMetrics metrics;
    private final boolean pessimisticLockEnabled;
    private final boolean optimisticLockEnabled;
    private final boolean atomicUpdateEnabled;

    public ReservationService(
        ReservationRepository reservationRepository,
        SlotRepository slotRepository,
        ApplicationEventPublisher eventPublisher,
        ReservationCreationService reservationCreationService,
        OptimisticReservationService optimisticReservationService,
        AtomicReservationService atomicReservationService,
        ReservationIdempotencyService reservationIdempotencyService,
        SlotCache slotCache,
        WaitflowMetrics metrics,
        @Value("${waitflow.reservation.pessimistic-lock-enabled:false}")
        boolean pessimisticLockEnabled,
        @Value("${waitflow.reservation.optimistic-lock-enabled:false}")
        boolean optimisticLockEnabled,
        @Value("${waitflow.reservation.atomic-update-enabled:false}")
        boolean atomicUpdateEnabled
    ) {
        this.reservationRepository = reservationRepository;
        this.slotRepository = slotRepository;
        this.eventPublisher = eventPublisher;
        this.reservationCreationService = reservationCreationService;
        this.optimisticReservationService = optimisticReservationService;
        this.atomicReservationService = atomicReservationService;
        this.reservationIdempotencyService = reservationIdempotencyService;
        this.slotCache = slotCache;
        this.metrics = metrics;
        this.pessimisticLockEnabled = pessimisticLockEnabled;
        this.optimisticLockEnabled = optimisticLockEnabled;
        this.atomicUpdateEnabled = atomicUpdateEnabled;
    }

    public ReservationResponse create(
        long slotId,
        ReservationCreateRequest request,
        String idempotencyKey
    ) {
        try {
            ReservationCreationResult result = reservationIdempotencyService.execute(
                idempotencyKey,
                slotId,
                request.userId(),
                () -> createReservation(slotId, request)
            );
            if (result.created()) {
                slotCache.evict(slotId);
            }
            metrics.recordReservationCreation(result.created() ? "created" : "replayed");
            return result.response();
        } catch (BusinessException exception) {
            metrics.recordReservationRejection(exception.getErrorCode());
            throw exception;
        } catch (RuntimeException exception) {
            metrics.recordReservationFailure();
            throw exception;
        }
    }

    private ReservationResponse createReservation(
        long slotId,
        ReservationCreateRequest request
    ) {
        if (atomicUpdateEnabled) {
            return atomicReservationService.create(slotId, request);
        } else if (optimisticLockEnabled) {
            return optimisticReservationService.create(slotId, request);
        }
        return reservationCreationService.create(
            slotId,
            request,
            pessimisticLockEnabled
        );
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
}

