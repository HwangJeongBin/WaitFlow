package com.waitflow.waitlist.controller;

import com.waitflow.common.security.DemoUserContext;
import com.waitflow.waitlist.dto.WaitlistCreateRequest;
import com.waitflow.waitlist.dto.ConditionalWaitlistCreateRequest;
import com.waitflow.waitlist.dto.WaitlistResponse;
import com.waitflow.waitlist.service.WaitlistService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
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
    private final DemoUserContext userContext;

    public WaitlistController(WaitlistService waitlistService, DemoUserContext userContext) {
        this.waitlistService = waitlistService;
        this.userContext = userContext;
    }

    @PostMapping("/slots/{slotId}/waitlists")
    public ResponseEntity<WaitlistResponse> register(
        @PathVariable long slotId,
        Authentication authentication,
        @Valid @RequestBody WaitlistCreateRequest request
    ) {
        userContext.requireMatchingUser(authentication, request.userId());
        WaitlistResponse response = waitlistService.register(slotId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/waitlists/conditions")
    public ResponseEntity<WaitlistResponse> registerCondition(
        Authentication authentication,
        @Valid @RequestBody ConditionalWaitlistCreateRequest request
    ) {
        userContext.requireMatchingUser(authentication, request.userId());
        WaitlistResponse response = waitlistService.registerCondition(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @DeleteMapping("/waitlists/{waitlistId}")
    public ResponseEntity<Void> cancel(
        @PathVariable long waitlistId,
        Authentication authentication
    ) {
        waitlistService.cancelOwnedBy(waitlistId, userContext.requireUser(authentication));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/users/{userId}/waitlists")
    public ResponseEntity<List<WaitlistResponse>> getUserWaitlists(
        @PathVariable long userId,
        Authentication authentication
    ) {
        userContext.requireMatchingUser(authentication, userId);
        return ResponseEntity.ok(waitlistService.getUserWaitlists(userId));
    }
}

