package com.waitflow.reservation.controller;

import com.waitflow.common.security.DemoUserContext;
import com.waitflow.reservation.dto.ReservationCreateRequest;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.dto.ReservationRescheduleRequest;
import com.waitflow.reservation.dto.UserReservationResponse;
import com.waitflow.reservation.service.ReservationService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ReservationController {

    private final ReservationService reservationService;
    private final DemoUserContext userContext;

    public ReservationController(
        ReservationService reservationService,
        DemoUserContext userContext
    ) {
        this.reservationService = reservationService;
        this.userContext = userContext;
    }

    @PostMapping("/slots/{slotId}/reservations")
    public ResponseEntity<ReservationResponse> create(
        @PathVariable long slotId,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestHeader(value = DemoUserContext.HEADER_NAME, required = false) Long actorUserId,
        @Valid @RequestBody ReservationCreateRequest request
    ) {
        userContext.requireMatchingUser(actorUserId, request.userId());
        ReservationResponse response = reservationService.create(
            slotId,
            request,
            idempotencyKey
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @DeleteMapping("/reservations/{reservationId}")
    public ResponseEntity<Void> cancel(
        @PathVariable long reservationId,
        @RequestHeader(value = DemoUserContext.HEADER_NAME, required = false) Long actorUserId
    ) {
        reservationService.cancelOwnedBy(
            reservationId,
            userContext.requireUser(actorUserId)
        );
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/reservations/{reservationId}/slot")
    public ResponseEntity<ReservationResponse> reschedule(
        @PathVariable long reservationId,
        @RequestHeader(value = DemoUserContext.HEADER_NAME, required = false) Long actorUserId,
        @Valid @RequestBody ReservationRescheduleRequest request
    ) {
        return ResponseEntity.ok(reservationService.reschedule(
            reservationId,
            request.targetSlotId(),
            userContext.requireUser(actorUserId)
        ));
    }

    @GetMapping("/users/{userId}/reservations")
    public ResponseEntity<List<UserReservationResponse>> getUserReservations(
        @PathVariable long userId,
        @RequestHeader(value = DemoUserContext.HEADER_NAME, required = false) Long actorUserId
    ) {
        userContext.requireMatchingUser(actorUserId, userId);
        return ResponseEntity.ok(reservationService.getUserReservations(userId));
    }
}

