package com.waitflow.reservation.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.common.metrics.WaitflowMetrics;
import com.waitflow.common.security.DemoUserContext;
import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.dto.UserReservationResponse;
import com.waitflow.reservation.event.ReservationCanceledEvent;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.slot.service.SlotCache;
import com.waitflow.user.repository.UserRepository;
import com.waitflow.waitlist.service.WaitlistReservationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class ReservationService {

    private final ReservationRepository reservationRepository;
    private final SlotRepository slotRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final ReservationCreationService reservationCreationService;
    private final OptimisticReservationService optimisticReservationService;
    private final AtomicReservationService atomicReservationService;
    private final ReservationIdempotencyService reservationIdempotencyService;
    private final ReservationRescheduleService reservationRescheduleService;
    private final SlotCache slotCache;
    private final WaitflowMetrics metrics;
    private final WaitlistReservationService waitlistReservationService;
    private final UserRepository userRepository;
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
        ReservationRescheduleService reservationRescheduleService,
        SlotCache slotCache,
        WaitflowMetrics metrics,
        WaitlistReservationService waitlistReservationService,
        UserRepository userRepository,
        @Value("${waitflow.reservation.pessimistic-lock-enabled:false}")
        boolean pessimisticLockEnabled,
        @Value("${waitflow.reservation.optimistic-lock-enabled:false}")
        boolean optimisticLockEnabled,
        @Value("${waitflow.reservation.atomic-update-enabled:true}")
        boolean atomicUpdateEnabled
    ) {
        this.reservationRepository = reservationRepository;
        this.slotRepository = slotRepository;
        this.eventPublisher = eventPublisher;
        this.reservationCreationService = reservationCreationService;
        this.optimisticReservationService = optimisticReservationService;
        this.atomicReservationService = atomicReservationService;
        this.reservationIdempotencyService = reservationIdempotencyService;
        this.reservationRescheduleService = reservationRescheduleService;
        this.slotCache = slotCache;
        this.metrics = metrics;
        this.waitlistReservationService = waitlistReservationService;
        this.userRepository = userRepository;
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
                request.waitlistId(),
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
        waitlistReservationService.validateClaim(
            slotId,
            request.userId(),
            request.waitlistId()
        );
        ReservationResponse response;
        if (atomicUpdateEnabled) {
            response = atomicReservationService.create(slotId, request);
        } else if (optimisticLockEnabled) {
            response = optimisticReservationService.create(slotId, request);
        } else {
            response = reservationCreationService.create(
                slotId,
                request,
                pessimisticLockEnabled
            );
        }
        waitlistReservationService.completeReservation(
            slotId,
            request.userId(),
            request.waitlistId()
        );
        return response;
    }

    @Transactional
    public void cancel(long reservationId) {
        cancel(reservationId, null);
    }

    @Transactional
    public void cancelOwnedBy(long reservationId, long actorUserId) {
        cancel(reservationId, actorUserId);
    }

    private void cancel(long reservationId, Long actorUserId) {
        Reservation reservation = reservationRepository.findByIdForUpdate(reservationId)
            .orElseThrow(() -> new BusinessException(ErrorCode.RESERVATION_NOT_FOUND));
        if (actorUserId != null) {
            DemoUserContext.verifyOwnership(actorUserId, reservation.getUserId());
        }

        if (reservation.isCanceled()) {
            throw new BusinessException(ErrorCode.ALREADY_CANCELED);
        }

        Slot slot = slotRepository.findByIdForUpdate(reservation.getSlotId())
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
        reservation.cancel();
        slot.cancelReservation();
        eventPublisher.publishEvent(ReservationCanceledEvent.create(slot.getId()));
    }

    public ReservationResponse reschedule(
        long reservationId,
        long targetSlotId,
        long actorUserId
    ) {
        ReservationResponse response = reservationRescheduleService.reschedule(
            reservationId,
            targetSlotId,
            actorUserId
        );
        slotCache.evict(targetSlotId);
        return response;
    }

    @Transactional(readOnly = true)
    public List<UserReservationResponse> getUserReservations(long userId) {
        if (!userRepository.existsById(userId)) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }

        List<Reservation> reservations = reservationRepository
            .findAllByUserIdOrderByCreatedAtDesc(userId);
        Map<Long, Slot> slotsById = slotRepository.findAllById(
            reservations.stream().map(Reservation::getSlotId).distinct().toList()
        ).stream().collect(Collectors.toMap(Slot::getId, Function.identity()));

        return reservations.stream()
            .map(reservation -> UserReservationResponse.from(
                reservation,
                slotsById.get(reservation.getSlotId())
            ))
            .toList();
    }

    private Slot getSlot(long slotId) {
        return slotRepository.findById(slotId)
            .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
    }
}

