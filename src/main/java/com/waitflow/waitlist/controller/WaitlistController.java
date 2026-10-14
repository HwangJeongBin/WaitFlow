package com.waitflow.waitlist.controller;

import com.waitflow.waitlist.dto.WaitlistCreateRequest;
import com.waitflow.waitlist.dto.ConditionalWaitlistCreateRequest;
import com.waitflow.waitlist.dto.WaitlistResponse;
import com.waitflow.waitlist.service.WaitlistService;
import jakarta.validation.Valid;
import java.util.List;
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
public class WaitlistController {

    private final WaitlistService waitlistService;

    public WaitlistController(WaitlistService waitlistService) {
        this.waitlistService = waitlistService;
    }

    @PostMapping("/slots/{slotId}/waitlists")
    public ResponseEntity<WaitlistResponse> register(
        @PathVariable long slotId,
        @Valid @RequestBody WaitlistCreateRequest request
    ) {
        WaitlistResponse response = waitlistService.register(slotId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/waitlists/conditions")
    public ResponseEntity<WaitlistResponse> registerCondition(
        @Valid @RequestBody ConditionalWaitlistCreateRequest request
    ) {
        WaitlistResponse response = waitlistService.registerCondition(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @DeleteMapping("/waitlists/{waitlistId}")
    public ResponseEntity<Void> cancel(@PathVariable long waitlistId) {
        waitlistService.cancel(waitlistId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/users/{userId}/waitlists")
    public ResponseEntity<List<WaitlistResponse>> getUserWaitlists(
        @PathVariable long userId
    ) {
        return ResponseEntity.ok(waitlistService.getUserWaitlists(userId));
    }
}

