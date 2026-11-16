package com.waitflow.reservation.service;

import com.waitflow.audit.domain.AdminAuditAction;
import com.waitflow.audit.service.AdminAuditService;
import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.dto.AdminReservationResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.user.domain.User;
import com.waitflow.user.repository.UserRepository;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminReservationService {

    private final ReservationRepository reservationRepository;
    private final UserRepository userRepository;
    private final SlotRepository slotRepository;
    private final ReservationService reservationService;
    private final AdminAuditService adminAuditService;

    public AdminReservationService(
        ReservationRepository reservationRepository,
        UserRepository userRepository,
        SlotRepository slotRepository,
        ReservationService reservationService,
        AdminAuditService adminAuditService
    ) {
        this.reservationRepository = reservationRepository;
        this.userRepository = userRepository;
        this.slotRepository = slotRepository;
        this.reservationService = reservationService;
        this.adminAuditService = adminAuditService;
    }

    @Transactional(readOnly = true)
    public List<AdminReservationResponse> getRecentReservations() {
        List<Reservation> reservations = reservationRepository
            .findFirst100ByOrderByCreatedAtDesc();
        Map<Long, User> usersById = userRepository.findAllById(
            reservations.stream().map(Reservation::getUserId).distinct().toList()
        ).stream().collect(Collectors.toMap(User::getId, Function.identity()));
        Map<Long, Slot> slotsById = slotRepository.findAllById(
            reservations.stream().map(Reservation::getSlotId).distinct().toList()
        ).stream().collect(Collectors.toMap(Slot::getId, Function.identity()));

        return reservations.stream()
            .map(reservation -> AdminReservationResponse.from(
                reservation,
                usersById.get(reservation.getUserId()),
                slotsById.get(reservation.getSlotId())
            ))
            .toList();
    }

    @Transactional
    public void cancel(long reservationId, String actorUsername) {
        reservationService.cancel(reservationId);
        adminAuditService.record(
            actorUsername,
            AdminAuditAction.RESERVATION_CANCELED,
            "RESERVATION",
            reservationId,
            "관리자에 의한 고객 예약 취소"
        );
    }
}
