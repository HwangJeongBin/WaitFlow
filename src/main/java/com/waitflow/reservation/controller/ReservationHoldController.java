package com.waitflow.reservation.controller;

import com.waitflow.common.security.DemoUserContext;
import com.waitflow.reservation.dto.ReservationHoldCreateRequest;
import com.waitflow.reservation.dto.ReservationHoldResponse;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.service.ReservationHoldService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ReservationHoldController {

    private final ReservationHoldService holdService;
    private final DemoUserContext userContext;

    public ReservationHoldController(
        ReservationHoldService holdService,
        DemoUserContext userContext
    ) {
        this.holdService = holdService;
        this.userContext = userContext;
    }

    @PostMapping("/slots/{slotId}/holds")
    public ResponseEntity<ReservationHoldResponse> create(
        @PathVariable long slotId,
        @RequestHeader(value = DemoUserContext.HEADER_NAME, required = false) Long actorUserId,
        @Valid @RequestBody ReservationHoldCreateRequest request
    ) {
        userContext.requireMatchingUser(actorUserId, request.userId());
        return ResponseEntity
            .status(HttpStatus.CREATED)
            .body(holdService.create(slotId, request));
    }

    @GetMapping("/users/{userId}/holds/active")
    public ResponseEntity<ReservationHoldResponse> findActive(
        @PathVariable long userId,
        @RequestHeader(value = DemoUserContext.HEADER_NAME, required = false) Long actorUserId
    ) {
        userContext.requireMatchingUser(actorUserId, userId);
        return holdService.findActiveByUserId(userId)
            .map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/holds/{holdId}/confirm")
    public ResponseEntity<ReservationResponse> confirm(
        @PathVariable String holdId,
        @RequestHeader(value = DemoUserContext.HEADER_NAME, required = false) Long actorUserId
    ) {
        return ResponseEntity
            .status(HttpStatus.CREATED)
            .body(holdService.confirm(holdId, userContext.requireUser(actorUserId)));
    }

    @DeleteMapping("/holds/{holdId}")
    public ResponseEntity<Void> cancel(
        @PathVariable String holdId,
        @RequestHeader(value = DemoUserContext.HEADER_NAME, required = false) Long actorUserId
    ) {
        holdService.cancel(holdId, userContext.requireUser(actorUserId));
        return ResponseEntity.noContent().build();
    }
}
