package com.waitflow.slot.controller;

import com.waitflow.slot.dto.SlotCapacityUpdateRequest;
import com.waitflow.slot.dto.SlotCreateRequest;
import com.waitflow.slot.dto.SlotResponse;
import com.waitflow.slot.dto.SlotStatusUpdateRequest;
import com.waitflow.slot.service.SlotAdminService;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/slots")
public class SlotAdminController {

    private final SlotAdminService slotAdminService;

    public SlotAdminController(SlotAdminService slotAdminService) {
        this.slotAdminService = slotAdminService;
    }

    @PostMapping
    public ResponseEntity<SlotResponse> create(
        @Valid @RequestBody SlotCreateRequest request,
        Authentication authentication
    ) {
        SlotResponse response = slotAdminService.create(request, authentication.getName());
        return ResponseEntity
            .created(URI.create("/api/v1/slots/" + response.slotId()))
            .body(response);
    }

    @PatchMapping("/{slotId}/capacity")
    public ResponseEntity<SlotResponse> updateCapacity(
        @PathVariable long slotId,
        @Valid @RequestBody SlotCapacityUpdateRequest request,
        Authentication authentication
    ) {
        return ResponseEntity.ok(slotAdminService.updateCapacity(
            slotId,
            request,
            authentication.getName()
        ));
    }

    @PatchMapping("/{slotId}/status")
    public ResponseEntity<SlotResponse> updateStatus(
        @PathVariable long slotId,
        @Valid @RequestBody SlotStatusUpdateRequest request,
        Authentication authentication
    ) {
        return ResponseEntity.ok(slotAdminService.updateStatus(
            slotId,
            request,
            authentication.getName()
        ));
    }
}
