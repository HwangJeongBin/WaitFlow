package com.waitflow.reservation.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.reservation.domain.Reservation;
import com.waitflow.reservation.domain.ReservationHold;
import com.waitflow.reservation.domain.ReservationStatus;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.repository.ReservationRepository;
import com.waitflow.slot.repository.SlotRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationHoldConfirmationService {

    private final ReservationRepository reservationRepository;
    private final SlotRepository slotRepository;
    private final JdbcTemplate jdbcTemplate;

    public ReservationHoldConfirmationService(
        ReservationRepository reservationRepository,
        SlotRepository slotRepository,
        JdbcTemplate jdbcTemplate
    ) {
        this.reservationRepository = reservationRepository;
        this.slotRepository = slotRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public ReservationResponse confirm(ReservationHold hold) {
        lock(hold.holdId());

        return reservationRepository.findByHoldId(hold.holdId())
            .map(ReservationResponse::from)
            .orElseGet(() -> createReservation(hold));
    }

    private ReservationResponse createReservation(ReservationHold hold) {
        if (reservationRepository.existsByUserIdAndSlotIdAndStatus(
            hold.userId(),
            hold.slotId(),
            ReservationStatus.RESERVED
        )) {
            throw new BusinessException(ErrorCode.ALREADY_RESERVED);
        }

        int updatedRows = slotRepository.incrementReservedCountIfAvailable(hold.slotId());
        if (updatedRows == 0) {
            var slot = slotRepository.findById(hold.slotId())
                .orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
            if (slot.isClosed()) {
                throw new BusinessException(ErrorCode.SLOT_CLOSED);
            }
            throw new BusinessException(ErrorCode.SLOT_FULL);
        }

        try {
            Reservation reservation = Reservation.createFromHold(
                hold.userId(),
                hold.slotId(),
                hold.holdId()
            );
            return ReservationResponse.from(reservationRepository.saveAndFlush(reservation));
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(ErrorCode.ALREADY_RESERVED);
        }
    }

    private void lock(String holdId) {
        jdbcTemplate.queryForObject(
            "SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))",
            Integer.class,
            holdId
        );
    }
}
