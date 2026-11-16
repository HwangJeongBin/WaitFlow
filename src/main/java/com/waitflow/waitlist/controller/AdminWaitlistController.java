package com.waitflow.waitlist.controller;

import com.waitflow.waitlist.dto.AdminWaitlistResponse;
import com.waitflow.waitlist.service.AdminWaitlistService;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/waitlists")
public class AdminWaitlistController {

    private final AdminWaitlistService adminWaitlistService;

    public AdminWaitlistController(AdminWaitlistService adminWaitlistService) {
        this.adminWaitlistService = adminWaitlistService;
    }

    @GetMapping
    public ResponseEntity<List<AdminWaitlistResponse>> getRecentWaitlists() {
        return ResponseEntity.ok(adminWaitlistService.getRecentWaitlists());
    }

    @DeleteMapping("/{waitlistId}")
    public ResponseEntity<Void> cancel(
        @PathVariable long waitlistId,
        Authentication authentication
    ) {
        adminWaitlistService.cancel(waitlistId, authentication.getName());
        return ResponseEntity.noContent().build();
    }
}
