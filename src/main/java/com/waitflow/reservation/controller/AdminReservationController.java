package com.waitflow.reservation.controller;

import com.waitflow.reservation.dto.AdminReservationResponse;
import com.waitflow.reservation.service.AdminReservationService;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/reservations")
public class AdminReservationController {

    private final AdminReservationService adminReservationService;

    public AdminReservationController(AdminReservationService adminReservationService) {
        this.adminReservationService = adminReservationService;
    }

    @GetMapping
    public ResponseEntity<List<AdminReservationResponse>> getRecentReservations() {
        return ResponseEntity.ok(adminReservationService.getRecentReservations());
    }

    @DeleteMapping("/{reservationId}")
    public ResponseEntity<Void> cancel(
        @PathVariable long reservationId,
        Authentication authentication
    ) {
        adminReservationService.cancel(reservationId, authentication.getName());
        return ResponseEntity.noContent().build();
    }
}
