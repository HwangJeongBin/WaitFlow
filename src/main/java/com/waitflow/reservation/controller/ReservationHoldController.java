package com.waitflow.reservation.controller;

import com.waitflow.common.security.DemoUserContext;
import com.waitflow.reservation.dto.ReservationHoldResponse;
import com.waitflow.reservation.dto.ReservationResponse;
import com.waitflow.reservation.service.ReservationHoldService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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
        Authentication authentication
    ) {
        return ResponseEntity
            .status(HttpStatus.CREATED)
            .body(holdService.create(slotId, userContext.requireUser(authentication)));
    }

    @GetMapping("/me/holds/active")
    public ResponseEntity<ReservationHoldResponse> findActive(
        Authentication authentication
    ) {
        return holdService.findActiveByUserId(userContext.requireUser(authentication))
            .map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/holds/{holdId}/confirm")
    public ResponseEntity<ReservationResponse> confirm(
        @PathVariable String holdId,
        Authentication authentication
    ) {
        return ResponseEntity
            .status(HttpStatus.CREATED)
            .body(holdService.confirm(holdId, userContext.requireUser(authentication)));
    }

    @DeleteMapping("/holds/{holdId}")
    public ResponseEntity<Void> cancel(
        @PathVariable String holdId,
        Authentication authentication
    ) {
        holdService.cancel(holdId, userContext.requireUser(authentication));
        return ResponseEntity.noContent().build();
    }
}
