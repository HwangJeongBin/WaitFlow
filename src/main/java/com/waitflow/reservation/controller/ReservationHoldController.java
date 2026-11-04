package com.waitflow.reservation.controller;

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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ReservationHoldController {

    private final ReservationHoldService holdService;

    public ReservationHoldController(ReservationHoldService holdService) {
        this.holdService = holdService;
    }

    @PostMapping("/slots/{slotId}/holds")
    public ResponseEntity<ReservationHoldResponse> create(
        @PathVariable long slotId,
        @Valid @RequestBody ReservationHoldCreateRequest request
    ) {
        return ResponseEntity
            .status(HttpStatus.CREATED)
            .body(holdService.create(slotId, request));
    }

    @GetMapping("/users/{userId}/holds/active")
    public ResponseEntity<ReservationHoldResponse> findActive(@PathVariable long userId) {
        return holdService.findActiveByUserId(userId)
            .map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/holds/{holdId}/confirm")
    public ResponseEntity<ReservationResponse> confirm(@PathVariable String holdId) {
        return ResponseEntity
            .status(HttpStatus.CREATED)
            .body(holdService.confirm(holdId));
    }

    @DeleteMapping("/holds/{holdId}")
    public ResponseEntity<Void> cancel(@PathVariable String holdId) {
        holdService.cancel(holdId);
        return ResponseEntity.noContent().build();
    }
}
